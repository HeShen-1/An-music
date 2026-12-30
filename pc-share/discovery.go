package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const (
	probePort  = 9837
	probeMagic = "ANMUSIC_DISCOVER_V1"
)

var mdnsGroup = &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: 5353}

type network struct {
	iface  net.Interface
	ip     net.IP
	subnet *net.IPNet
}

func lanIPv4(ip net.IP) bool {
	return ip.To4() != nil && !ip.IsLoopback() && !ip.IsUnspecified() && !ip.IsLinkLocalUnicast()
}

func lanNetworks() []network {
	var result []network
	interfaces, _ := net.Interfaces()
	for _, iface := range interfaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, addr := range addrs {
			ipnet, ok := addr.(*net.IPNet)
			if !ok {
				continue
			}
			ip := ipnet.IP.To4()
			if lanIPv4(ip) {
				result = append(result, network{iface: iface, ip: ip, subnet: ipnet})
			}
		}
	}
	return preferLAN(result)
}

func preferLAN(networks []network) []network {
	var physical []network
	for _, lan := range networks {
		name := strings.ToLower(lan.iface.Name)
		virtual := strings.HasPrefix(name, "br-") || strings.HasPrefix(name, "wg") || strings.HasPrefix(name, "utun")
		for _, hint := range []string{"wsl", "vethernet", "hyper-v", "docker", "veth", "tailscale", "wireguard", "zerotier", "loopback", "vmware", "virtualbox", "vboxnet", "virbr"} {
			if strings.Contains(name, hint) {
				virtual = true
				break
			}
		}
		if !virtual {
			physical = append(physical, lan)
		}
	}
	if len(physical) == 0 {
		return networks
	}
	return physical
}

// Keep all usable addresses for manual pairing, but advertise only one per interface.
func mdnsNetworks(networks []network) []network {
	seen := make(map[int]bool)
	var selected []network
	for _, lan := range networks {
		if lan.iface.Flags&net.FlagMulticast == 0 || seen[lan.iface.Index] {
			continue
		}
		seen[lan.iface.Index] = true
		selected = append(selected, lan)
	}
	return selected
}

func startDiscovery(name string, port int, networks []network, id string) func() {
	var stops []func()
	udp, err := startProbe(probePort, name, port, id, networks)
	if err != nil {
		fmt.Fprintln(os.Stderr, "UDP 自动发现不可用：", err)
	} else {
		stops = append(stops, func() { udp.Close() })
	}
	for _, lan := range mdnsNetworks(networks) {
		stop, err := startMDNS(lan, name, port, id)
		if err != nil {
			fmt.Fprintf(os.Stderr, "%s 上 mDNS 不可用：%v\n", lan.iface.Name, err)
			continue
		}
		stops = append(stops, stop)
	}
	return func() {
		for _, stop := range stops {
			stop()
		}
	}
}

func probeSenderAllowed(ip net.IP, networks []network) bool {
	if ip == nil {
		return false
	}
	if ip.IsLoopback() {
		return true
	}
	for _, lan := range networks {
		if lan.subnet != nil && lan.subnet.Contains(ip) {
			return true
		}
	}
	return false
}

func startProbe(port int, name string, httpPort int, id string, networks []network) (*net.UDPConn, error) {
	lc := net.ListenConfig{Control: func(_, _ string, raw syscall.RawConn) error {
		var optErr error
		if err := raw.Control(func(fd uintptr) { optErr = setReuseAddr(fd) }); err != nil {
			return err
		}
		return optErr
	}}
	conn, err := lc.ListenPacket(context.Background(), "udp4", ":"+strconv.Itoa(port))
	if err != nil {
		return nil, err
	}
	c := conn.(*net.UDPConn)
	reply, _ := json.Marshal(map[string]any{
		"magic": "ANMUSIC_PEER_V1", "version": 1, "name": name, "port": httpPort, "root": "/", "keyRequired": true, "deviceId": id,
	})
	go func() {
		var buf [512]byte
		lastReply := make(map[string]time.Time)
		for {
			n, sender, err := c.ReadFromUDP(buf[:])
			if err != nil {
				return
			}
			if sender == nil || !probeSenderAllowed(sender.IP, networks) {
				continue
			}
			if string(buf[:n]) == probeMagic {
				now := time.Now()
				ipKey := sender.IP.String()
				if prev, ok := lastReply[ipKey]; ok && now.Sub(prev) < 100*time.Millisecond {
					continue
				}
				if len(lastReply) > 512 {
					clear(lastReply)
				}
				lastReply[ipKey] = now
				c.WriteToUDP(reply, sender)
			}
		}
	}()
	return c, nil
}

func startMDNS(lan network, name string, port int, id string) (func(), error) {
	c, err := net.ListenMulticastUDP("udp4", &lan.iface, mdnsGroup)
	if err != nil {
		return nil, err
	}
	raw, err := c.SyscallConn()
	if err != nil {
		c.Close()
		return nil, err
	}
	var optErr error
	if err = raw.Control(func(fd uintptr) {
		optErr = setMulticastTTL(fd)
		if optErr == nil {
			optErr = setMulticastIface(fd, lan.ip)
		}
	}); err != nil || optErr != nil {
		c.Close()
		if err != nil {
			return nil, err
		}
		return nil, optErr
	}
	return serveMDNS(c, mdnsGroup, lan.subnet, newPeer(name, port, lan.ip, id))
}

func serveMDNS(c *net.UDPConn, group *net.UDPAddr, subnet *net.IPNet, peer peer) (func(), error) {
	announcement := peer.packet(120, nil)
	if _, err := c.WriteToUDP(announcement, group); err != nil {
		c.Close()
		return nil, err
	}
	repeated := make(chan struct{})
	repeat := time.AfterFunc(time.Second, func() {
		defer close(repeated)
		c.WriteToUDP(announcement, group)
	})
	done := make(chan struct{})
	go func() {
		defer close(done)
		defer c.Close()
		defer func() {
			// An already running announcement must finish before the goodbye.
			if !repeat.Stop() {
				<-repeated
			}
			c.WriteToUDP(peer.packet(0, nil), group)
		}()
		var buf [9000]byte
		for {
			n, sender, err := c.ReadFromUDP(buf[:])
			if err != nil {
				return
			}
			if sender == nil || !subnet.Contains(sender.IP) {
				continue
			}
			q, unicast := peer.query(buf[:n])
			if q == nil {
				continue
			}
			dest, reply := group, announcement
			if sender.Port != group.Port {
				dest, reply = sender, peer.packet(10, q)
			} else if unicast {
				dest = sender
			}
			c.WriteToUDP(reply, dest)
		}
	}()
	return func() {
		c.SetReadDeadline(time.Now())
		<-done
	}, nil
}
