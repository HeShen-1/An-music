package main

import (
	"bytes"
	"encoding/json"
	"net"
	"reflect"
	"testing"
	"time"
)

func TestUDPProbe(t *testing.T) {
	listener, err := startProbe(0, "客厅", 9840)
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
	want := map[string]any{"magic": "ANMUSIC_PEER_V1", "version": float64(1), "name": "客厅", "port": float64(9840), "root": "/", "keyRequired": true}
	if err := json.Unmarshal(b[:n], &got); err != nil || !reflect.DeepEqual(want, got) {
		t.Fatal(err, got)
	}
}

func TestMDNSPacket(t *testing.T) {
	p := newPeer("房间", 9836, net.IPv4(192, 168, 1, 2))
	if p.instance != "房间._anmusic-dav._tcp.local." {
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
			if i == 0 {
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
				if string(data) != "\x06root=/\x09version=1\x05key=1" {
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
	p := newPeer("PC", 9836, net.IPv4(192, 168, 1, 2))
	for _, msg := range [][]byte{question(service, 12), question(p.instance, 33), question(p.instance, 16), question(p.host, 1), question("PC._ANMUSIC-DAV._tcp.local.", 255)} {
		if q, uni := p.query(msg); q == nil || uni {
			t.Fatal(msg)
		}
		for i := range msg {
			if q, _ := p.query(msg[:i]); q != nil {
				t.Fatal("truncated query matched", i)
			}
		}
	}
	msg := question(service, 1)
	msg[0] = 9
	msg[5] = 2
	msg = append(msg, 2, 'P', 'C', 0xc0, 12, 0, 33, 0x80, 1)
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
