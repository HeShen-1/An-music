package main

import (
	"encoding/json"
	"fmt"
	"net"
	"os"
	"time"
)

const (
	probePort  = 9837
	probeMagic = "ANMUSIC_DISCOVER_V1"
)

var mdnsGroup = &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: 5353}

type network struct {
	iface net.Interface
	ip    net.IP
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
			if ip != nil && !ip.IsLoopback() && !ip.IsUnspecified() {
				result = append(result, network{iface, ip})
			}
		}
	}
	return result
}

func startDiscovery(name string, port int, networks []network) func() {
	var stops []func()
	udp, err := startProbe(probePort, name, port)
	if err != nil {
		fmt.Fprintln(os.Stderr, "UDP 自动发现不可用：", err)
	} else {
		stops = append(stops, func() { udp.Close() })
	}
	for _, lan := range networks {
		if lan.iface.Flags&net.FlagMulticast == 0 {
			continue
		}
		stop, err := startMDNS(lan, name, port)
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

func startProbe(port int, name string, httpPort int) (*net.UDPConn, error) {
	c, err := net.ListenUDP("udp4", &net.UDPAddr{Port: port})
	if err != nil {
		return nil, err
	}
	reply, _ := json.Marshal(map[string]any{
		"magic": "ANMUSIC_PEER_V1", "version": 1, "name": name, "port": httpPort, "root": "/", "keyRequired": true,
	})
	go func() {
		var buf [512]byte
		for {
			n, sender, err := c.ReadFromUDP(buf[:])
			if err != nil {
				return
			}
			if string(buf[:n]) == probeMagic {
				c.WriteToUDP(reply, sender)
			}
		}
	}()
	return c, nil
}

func startMDNS(lan network, name string, port int) (func(), error) {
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
	if err = raw.Control(func(fd uintptr) { optErr = setMulticastTTL(fd) }); err != nil || optErr != nil {
		c.Close()
		if err != nil {
			return nil, err
		}
		return nil, optErr
	}
	peer := newPeer(name, port, lan.ip)
	announcement := peer.packet(120, nil)
	if _, err = c.WriteToUDP(announcement, mdnsGroup); err != nil {
		c.Close()
		return nil, err
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		defer c.Close()
		defer c.WriteToUDP(peer.packet(0, nil), mdnsGroup)
		var buf [9000]byte
		for {
			n, sender, err := c.ReadFromUDP(buf[:])
			if err != nil {
				return
			}
			q, unicast := peer.query(buf[:n])
			if q == nil {
				continue
			}
			dest, reply := mdnsGroup, announcement
			if sender.Port != mdnsGroup.Port {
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
