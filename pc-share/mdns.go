package main

import (
	"encoding/binary"
	"fmt"
	"net"
	"strings"
)

const (
	service = "_anmusic-dav._tcp.local."
	typeA   = 1
	typePTR = 12
	typeTXT = 16
	typeSRV = 33
	typeANY = 255
)

type peer struct {
	instance, host, id string
	port               uint16
	ip                 net.IP
}

func mdnsInstanceLabel(name, id string) string {
	suffix := ""
	if len(id) >= 6 {
		suffix = "-" + id[:6]
	} else if id != "" {
		suffix = "-" + id
	}
	maxBase := 63 - len(suffix)
	var base strings.Builder
	for _, r := range name {
		if base.Len()+len(string(r)) > maxBase {
			break
		}
		base.WriteRune(r)
	}
	if base.Len() == 0 {
		return "AnMusic" + suffix
	}
	return base.String() + suffix
}

func newPeer(name string, port int, ip net.IP, id string) peer {
	ip = ip.To4()
	return peer{mdnsInstanceLabel(name, id) + "." + service, fmt.Sprintf("anmusic-%x.local.", []byte(ip)), id, uint16(port), ip}
}

func dnsName(name string) []byte {
	var wire []byte
	for _, part := range strings.Split(strings.TrimSuffix(name, "."), ".") {
		wire = append(wire, byte(len(part)))
		wire = append(wire, part...)
	}
	return append(wire, 0)
}

// Decode compressed names with backwards-only pointers and bounded traversal.
// next is the position after the original name, not after the pointer target.
func readName(msg []byte, off int) (string, int) {
	var name strings.Builder
	next := -1
	for hops := 0; hops < 128 && off >= 0 && off < len(msg); hops++ {
		n := int(msg[off])
		if n == 0 {
			if next < 0 {
				next = off + 1
			}
			return name.String(), next
		}
		if n&0xc0 == 0xc0 {
			if off+1 >= len(msg) {
				break
			}
			target := (n&63)<<8 | int(msg[off+1])
			if target < 12 || target >= off {
				break
			}
			if next < 0 {
				next = off + 2
			}
			off = target
			continue
		}
		off++
		if n > 63 || off+n > len(msg) || name.Len()+n+1 > 254 {
			break
		}
		name.Write(msg[off : off+n])
		name.WriteByte('.')
		off += n
	}
	return "", -1
}

var be = binary.BigEndian

// Return just the header and questions for legacy unicast responses.
func (p peer) query(msg []byte) ([]byte, bool) {
	if len(msg) < 12 || msg[2]&0xf8 != 0 || msg[3]&0x0f != 0 {
		return nil, false
	}
	count := int(be.Uint16(msg[4:]))
	off := 12
	matched, unicast := false, false
	for i := 0; i < count; i++ {
		name, end := readName(msg, off)
		if end < 0 || end+4 > len(msg) {
			return nil, false
		}
		typ, class := be.Uint16(msg[end:]), be.Uint16(msg[end+2:])
		off = end + 4
		if class&0x7fff != 1 && class&0x7fff != typeANY {
			continue
		}
		if (strings.EqualFold(name, service) && (typ == typePTR || typ == typeANY)) ||
			(strings.EqualFold(name, p.instance) && (typ == typeSRV || typ == typeTXT || typ == typeANY)) ||
			(strings.EqualFold(name, p.host) && (typ == typeA || typ == typeANY)) {
			matched = true
			unicast = unicast || class&0x8000 != 0
		}
	}
	if !matched {
		return nil, false
	}
	return msg[:off], unicast
}

func (p peer) packet(ttl uint32, legacy []byte) []byte {
	msg := make([]byte, 12)
	if legacy != nil {
		msg = append(msg[:0], legacy...)
		clear(msg[6:12])
	}
	be.PutUint16(msg[2:], 0x8400) // authoritative response
	be.PutUint16(msg[6:], 4)
	add := func(name string, typ uint16, data []byte) {
		class := uint16(1)
		if typ != typePTR && legacy == nil && ttl > 0 {
			class |= 0x8000
		}
		msg = append(msg, dnsName(name)...)
		msg = be.AppendUint16(msg, typ)
		msg = be.AppendUint16(msg, class)
		msg = be.AppendUint32(msg, ttl)
		msg = be.AppendUint16(msg, uint16(len(data)))
		msg = append(msg, data...)
	}
	add(service, typePTR, dnsName(p.instance))
	srv := be.AppendUint16(make([]byte, 4), p.port)
	add(p.instance, typeSRV, append(srv, dnsName(p.host)...))
	var txt []byte
	for _, field := range []string{"root=/", "version=1", "key=1", "id=" + p.id} {
		txt = append(txt, byte(len(field)))
		txt = append(txt, field...)
	}
	add(p.instance, typeTXT, txt)
	add(p.host, typeA, p.ip)
	return msg
}
