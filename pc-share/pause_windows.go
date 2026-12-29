//go:build windows

package main

import (
	"bufio"
	"fmt"
	"os"
)

func pauseOnError() {
	fmt.Fprint(os.Stderr, "按回车键退出…")
	bufio.NewReader(os.Stdin).ReadString('\n')
}
