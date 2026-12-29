//go:build unix

package main

import "syscall"

func setMulticastTTL(fd uintptr) error {
	return syscall.SetsockoptByte(int(fd), syscall.IPPROTO_IP, syscall.IP_MULTICAST_TTL, 255)
}
