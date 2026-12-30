//go:build !windows

package main

const windowsGUI = false

func prepareConsole([]string)   {}
func showError(error)           {}
func runGUI(*application) error { panic("Windows only") }

func acquireGUIInstance(string, []string) (func(), error) { panic("Windows only") }
