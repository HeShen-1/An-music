package main

import (
	"net"
	"syscall"
	"testing"
)

func TestMulticastInterface(t *testing.T) {
	c, err := net.ListenUDP("udp4", &net.UDPAddr{})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	raw, err := c.SyscallConn()
	if err != nil {
		t.Fatal(err)
	}
	ip := net.IPv4(127, 0, 0, 1)
	var got [4]byte
	var optErr error
	err = raw.Control(func(fd uintptr) {
		if optErr = setMulticastIface(fd, ip); optErr == nil {
			got, optErr = syscall.GetsockoptInet4Addr(int(fd), syscall.IPPROTO_IP, syscall.IP_MULTICAST_IF)
		}
	})
	if err != nil || optErr != nil || !net.IP(got[:]).Equal(ip) {
		t.Fatal(got, err, optErr)
	}
}
