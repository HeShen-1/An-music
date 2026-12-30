package main

import (
	"errors"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"runtime"
	"strings"
	"sync/atomic"
	"unicode"
	"unicode/utf8"
)

type sandbox struct {
	dir      string
	identity string
	root     *os.Root
	refs     atomic.Int64
}

func openSandbox(dir string) (*sandbox, error) {
	abs, err := filepath.Abs(dir)
	if err != nil {
		return nil, err
	}
	real, err := filepath.EvalSymlinks(abs)
	if err != nil {
		return nil, err
	}
	root, err := os.OpenRoot(real)
	if err != nil {
		return nil, err
	}
	box := &sandbox{dir: real, identity: rootIdentity(root, real), root: root}
	box.refs.Store(1) // one store reference plus one per in-flight request
	return box, nil
}

func sameCanonicalPath(a, b string) bool {
	ca, cb := filepath.Clean(a), filepath.Clean(b)
	if runtime.GOOS == "windows" {
		return strings.EqualFold(ca, cb)
	}
	return ca == cb
}

// Re-opening a previously saved folder must not silently follow a newly
// introduced symlink or share a swapped removable drive / recreated directory.
func openSavedSandbox(f sharedFolder) (*sandbox, error) {
	clean := filepath.Clean(f.Path)
	real, err := filepath.EvalSymlinks(clean)
	if err != nil {
		return nil, err
	}
	if !sameCanonicalPath(real, clean) {
		return nil, errors.New("共享目录指向目标已变更，需重新授权")
	}
	root, err := os.OpenRoot(real)
	if err != nil {
		return nil, err
	}
	id := rootIdentity(root, real)
	if f.Identity != "" && id != "" && id != f.Identity {
		root.Close()
		return nil, errors.New("共享目录底层对象已变更，需重新授权")
	}
	box := &sandbox{dir: real, identity: id, root: root}
	box.refs.Store(1)
	return box, nil
}

func (s *sandbox) release() {
	if s.refs.Add(-1) == 0 {
		s.root.Close()
	}
}

func allowedName(name string) bool {
	// Reject Windows drive names, alternate data streams and ambiguous aliases.
	return name != "" && utf8.ValidString(name) && !strings.ContainsAny(name, "/\\:") &&
		strings.IndexFunc(name, unicode.IsControl) < 0 && !strings.HasSuffix(name, " ") &&
		!strings.HasSuffix(name, ".") && !strings.HasPrefix(name, ".")
}

func pathStatus(err error) int {
	if errors.Is(err, os.ErrNotExist) {
		return http.StatusNotFound
	}
	return http.StatusForbidden
}

// URL.Path is already decoded once by net/http. Validate before cleaning.
func validPath(raw string) bool {
	if !strings.HasPrefix(raw, "/") {
		return false
	}
	for _, part := range strings.Split(raw, "/") {
		if part == "" || part == "." {
			continue
		}
		if !allowedName(part) || !filepath.IsLocal(part) {
			return false
		}
	}
	return true
}

// Resolve each prefix so even a missing file under an external link is forbidden.
func (s *sandbox) lookup(raw string) (string, os.FileInfo, int) {
	if !validPath(raw) {
		return "", nil, http.StatusForbidden
	}
	rel := "."
	for _, part := range strings.Split(path.Clean(raw), "/") {
		if part == "" {
			continue
		}
		var status int
		rel, status = s.resolve(rel, part)
		if status != http.StatusOK {
			return "", nil, status
		}
	}
	// Keep actual filesystem operations rooted even if a link changes after validation.
	info, err := s.root.Stat(rel)
	if err != nil {
		return "", nil, pathStatus(err)
	}
	return rel, info, entryStatus(info, rel, raw)
}

func (s *sandbox) resolve(rel, part string) (string, int) {
	target, err := filepath.EvalSymlinks(filepath.Join(s.dir, rel, part))
	if err != nil {
		// A dangling link cannot be proven to stay inside the share.
		if link, e := s.root.Lstat(filepath.Join(rel, part)); e == nil && link.Mode()&os.ModeSymlink != 0 {
			return "", http.StatusForbidden
		}
		return "", pathStatus(err)
	}
	rel, err = filepath.Rel(s.dir, target)
	if err != nil || filepath.IsAbs(rel) || strings.HasPrefix(rel, "..") {
		return "", http.StatusForbidden
	}
	if rel != "." {
		for _, name := range strings.Split(filepath.ToSlash(rel), "/") {
			if !allowedName(name) {
				return "", http.StatusForbidden
			}
		}
	}
	return rel, http.StatusOK
}

// The parent has already been resolved. Use its directory handle for a
// single-component lstat. Only links require resolving a target path.
func (s *sandbox) evalChild(parent *os.Root, rel, name string) (os.FileInfo, int) {
	if !allowedName(name) || !filepath.IsLocal(name) {
		return nil, http.StatusForbidden
	}
	info, err := parent.Lstat(name)
	if err != nil {
		return nil, pathStatus(err)
	}
	if info.Mode()&(os.ModeSymlink|os.ModeIrregular) != 0 {
		target, status := s.resolve(rel, name)
		if status != http.StatusOK {
			return nil, status
		}
		info, err = s.root.Stat(target)
		if err != nil {
			return nil, pathStatus(err)
		}
		return info, entryStatus(info, target, name)
	}
	return info, entryStatus(info, name, name)
}

func entryStatus(info os.FileInfo, rel, raw string) int {
	if !info.IsDir() {
		targetType := mediaType(filepath.ToSlash(rel))
		if !info.Mode().IsRegular() || targetType == "" || mediaType(path.Clean(raw)) != targetType {
			return http.StatusForbidden
		}
	}
	return http.StatusOK
}
