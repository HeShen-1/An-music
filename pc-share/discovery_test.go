package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"net"
	"os"
	"reflect"
	"testing"
	"time"
)

func TestMDNSNetworks(t *testing.T) {
	for _, ip := range []string{"169.254.0.1", "169.254.255.254", "127.0.0.1", "0.0.0.0", "fe80::1"} {
		if lanIPv4(net.ParseIP(ip)) {
			t.Errorf("unexpected LAN address %s", ip)
		}
	}
	wifi := net.Interface{Index: 4, Flags: net.FlagMulticast}
	primary := network{iface: wifi, ip: net.IPv4(192, 168, 1, 2)}
	secondary := network{iface: wifi, ip: net.IPv4(192, 168, 1, 3)}
	virtual := network{iface: net.Interface{Index: 8, Flags: net.FlagMulticast}, ip: net.IPv4(172, 16, 1, 2)}
	got := mdnsNetworks([]network{primary, secondary, virtual, {iface: net.Interface{Index: 9}}})
	if !lanIPv4(primary.ip) || !reflect.DeepEqual(got, []network{primary, virtual}) {
		t.Fatal(got)
	}
}

// Use separate loopback sockets for group packets and legacy unicast replies.
func TestMDNSSubnetAndAnnouncements(t *testing.T) {
	for _, tc := range []struct {
		subnet string
		local  bool
	}{
		{"127.0.0.0/8", true},
		{"172.16.0.0/16", false},
	} {
		t.Run(tc.subnet, func(t *testing.T) {
			listen := func() *net.UDPConn {
				c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
				if err != nil {
					t.Fatal(err)
				}
				t.Cleanup(func() { c.Close() })
				return c
			}
			server, group, client := listen(), listen(), listen()
			_, subnet, err := net.ParseCIDR(tc.subnet)
			if err != nil {
				t.Fatal(err)
			}
			p := newPeer("PC", 9836, subnet.IP, testDeviceID)
			start := time.Now()
			stop, err := serveMDNS(server, group.LocalAddr().(*net.UDPAddr), subnet, p)
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(stop)
			expect := func(c *net.UDPConn, want []byte) {
				t.Helper()
				c.SetReadDeadline(time.Now().Add(3 * time.Second))
				var buf [1500]byte
				n, _, err := c.ReadFromUDP(buf[:])
				if err != nil || !bytes.Equal(buf[:n], want) {
					t.Fatalf("unexpected packet (%d bytes): %v", n, err)
				}
			}
			expect(group, p.packet(120, nil))
			q := question(service, typePTR)
			if _, err := client.WriteToUDP(q, server.LocalAddr().(*net.UDPAddr)); err != nil {
				t.Fatal(err)
			}
			if tc.local {
				expect(client, p.packet(10, q))
				// Stop before the second announcement.
			} else {
				expect(group, p.packet(120, nil))
				if time.Since(start) < 900*time.Millisecond {
					t.Fatal("announcement repeated too early")
				}
				client.SetReadDeadline(time.Now().Add(100 * time.Millisecond))
				if _, _, err := client.ReadFromUDP(make([]byte, 1500)); !errors.Is(err, os.ErrDeadlineExceeded) {
					t.Fatal("cross-subnet reply", err)
				}
			}
			stop()
			expect(group, p.packet(0, nil))
		})
	}
}

func TestUDPProbe(t *testing.T) {
	listener, err := startProbe(0, "客厅", 9840, testDeviceID, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	dest := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: listener.LocalAddr().(*net.UDPAddr).Port}
	c, err := net.DialUDP("udp4", nil, dest)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(2 * time.Second))
	if _, err = c.Write([]byte("ANMUSIC_DISCOVER_V1")); err != nil {
		t.Fatal(err)
	}
	var b [512]byte
	n, err := c.Read(b[:])
	if err != nil {
		t.Fatal(err)
	}
	var got map[string]any
	want := map[string]any{"magic": "ANMUSIC_PEER_V1", "version": float64(1), "name": "客厅", "port": float64(9840), "root": "/", "keyRequired": true, "deviceId": testDeviceID}
	if err := json.Unmarshal(b[:n], &got); err != nil || !reflect.DeepEqual(want, got) {
		t.Fatal(err, got)
	}
}

func TestMDNSPacket(t *testing.T) {
	p := newPeer("房间", 9836, net.IPv4(192, 168, 1, 2), testDeviceID)
	if p.instance != "房间-"+testDeviceID[:6]+"._anmusic-dav._tcp.local." {
		t.Fatal(p)
	}
	for _, ttl := range []uint32{120, 0} {
		msg := p.packet(ttl, nil)
		if !bytes.Equal(msg[:12], []byte{0, 0, 0x84, 0, 0, 0, 0, 4, 0, 0, 0, 0}) {
			t.Fatal(msg)
		}
		off := 12
		for i, typ := range []uint16{12, 33, 16, 1} {
			name, end := readName(msg, off)
			if end < 0 || end+10 > len(msg) {
				t.Fatal("invalid RR", i)
			}
			owner := []string{service, p.instance, p.instance, p.host}[i]
			class := uint16(0x8001)
			if i == 0 || ttl == 0 {
				class = 1
			}
			if name != owner || be.Uint16(msg[end:]) != typ || be.Uint16(msg[end+2:]) != class || be.Uint32(msg[end+4:]) != ttl {
				t.Fatal("wrong RR", name, i)
			}
			size := int(be.Uint16(msg[end+8:]))
			start := end + 10
			off = start + size
			if off > len(msg) {
				t.Fatal("bad record length")
			}
			data := msg[start:off]
			switch typ {
			case 12:
				if target, next := readName(msg, start); target != p.instance || next != off {
					t.Fatal(target, next)
				}
			case 33:
				if !bytes.Equal(data[:6], []byte{0, 0, 0, 0, 0x26, 0x6c}) {
					t.Fatal(data)
				}
				if target, next := readName(msg, start+6); target != p.host || next != off {
					t.Fatal(target, next)
				}
			case 16:
				if string(data) != "\x06root=/\x09version=1\x05key=1\x23id="+testDeviceID {
					t.Fatal(data)
				}
			case 1:
				if !bytes.Equal(data, []byte{192, 168, 1, 2}) {
					t.Fatal(data)
				}
			}
		}
		if off != len(msg) {
			t.Fatal("trailing bytes")
		}
	}
}

func question(name string, typ byte) []byte {
	msg := make([]byte, 12)
	msg[5] = 1
	msg = append(msg, dnsName(name)...)
	return append(msg, 0, typ, 0, 1)
}

func TestMDNSQueries(t *testing.T) {
	p := newPeer("PC", 9836, net.IPv4(192, 168, 1, 2), testDeviceID)
	rcode := question(service, 12)
	rcode[3] = 3
	if q, _ := p.query(rcode); q != nil {
		t.Error("matched a query with a non-zero RCODE")
	}
	for _, msg := range [][]byte{question(service, 12), question(p.instance, 33), question(p.instance, 16), question(p.host, 1), question("PC-"+testDeviceID[:6]+"._ANMUSIC-DAV._tcp.local.", 255)} {
		if q, uni := p.query(msg); q == nil || uni {
			t.Fatal(msg)
		}
		for i := range msg {
			if q, _ := p.query(msg[:i]); q != nil {
				t.Fatal("truncated query matched", i)
			}
		}
	}
	label := mdnsInstanceLabel("PC", testDeviceID)
	msg := question(service, 1)
	msg[0] = 9
	msg[5] = 2
	msg = append(msg, byte(len(label)))
	msg = append(msg, label...)
	msg = append(msg, 0xc0, 12, 0, 33, 0x80, 1)
	q, uni := p.query(msg)
	if q == nil || !uni {
		t.Fatal("compressed SRV query")
	}
	legacy := p.packet(10, q)
	if legacy[0] != 9 || legacy[5] != 2 || !bytes.Equal(legacy[12:len(q)], q[12:]) {
		t.Fatal("legacy question lost")
	}
	for _, bad := range [][]byte{question("other.local.", 1), question(service, 16), p.packet(120, nil), append(msg[:12], 0xc0, 12), append(msg[:12], 64), append(msg[:12], 0xc0)} {
		if q, _ := p.query(bad); q != nil {
			t.Fatal("invalid query matched")
		}
	}
}

func TestPreferLAN(t *testing.T) {
	var virtual []network
	for _, name := range []string{"WSL", "vEthernet (Default Switch)", "Hyper-V", "docker0", "br-abc", "veth231", "Tailscale", "WireGuard", "wg0", "ZeroTier One", "Loopback", "VMware Network Adapter", "VirtualBox", "vboxnet0", "utun1"} {
		virtual = append(virtual, network{iface: net.Interface{Name: name}})
	}
	if got := preferLAN(virtual); !reflect.DeepEqual(got, virtual) {
		t.Fatal("no fallback", got)
	}
	lan := []network{{iface: net.Interface{Name: "Wi-Fi"}}, {iface: net.Interface{Name: "以太网"}}}
	if got := preferLAN(append(virtual, lan...)); !reflect.DeepEqual(got, lan) {
		t.Fatal(got)
	}
}

func TestProbeReuse(t *testing.T) {
	first, err := startProbe(0, "PC", 9836, testDeviceID, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer first.Close()
	second, err := startProbe(first.LocalAddr().(*net.UDPAddr).Port, "PC2", 9838, testDeviceID, nil)
	if err != nil {
		t.Fatal(err)
	}
	second.Close()
}
