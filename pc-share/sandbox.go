package main

import (
	"errors"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"
)

type sandbox struct {
	dir  string
	root *os.Root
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
	return &sandbox{dir: real, root: root}, nil
}

func allowedName(name string) bool {
	// Reject Windows drive names, alternate data streams and ambiguous aliases.
	return utf8.ValidString(name) && !strings.ContainsAny(name, "\\:") &&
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
// Resolve each prefix so even a missing file under an external link is forbidden.
func (s *sandbox) lookup(raw string) (string, os.FileInfo, int) {
	if !strings.HasPrefix(raw, "/") {
		return "", nil, http.StatusForbidden
	}
	for _, part := range strings.Split(raw, "/") {
		if part == "" || part == "." {
			continue
		}
		if !allowedName(part) || !filepath.IsLocal(part) {
			return "", nil, http.StatusForbidden
		}
	}
	rel := "."
	for _, part := range strings.Split(path.Clean(raw), "/") {
		if part == "" {
			continue
		}
		target, err := filepath.EvalSymlinks(filepath.Join(s.dir, rel, part))
		if err != nil {
			// A dangling link cannot be proven to stay inside the share.
			if link, e := s.root.Lstat(filepath.Join(rel, part)); e == nil && link.Mode()&os.ModeSymlink != 0 {
				return "", nil, http.StatusForbidden
			}
			return "", nil, pathStatus(err)
		}
		rel, err = filepath.Rel(s.dir, target)
		if err != nil || filepath.IsAbs(rel) || strings.HasPrefix(rel, "..") {
			return "", nil, http.StatusForbidden
		}
		if rel != "." {
			for _, name := range strings.Split(filepath.ToSlash(rel), "/") {
				if !allowedName(name) {
					return "", nil, http.StatusForbidden
				}
			}
		}
	}
	// Keep actual filesystem operations rooted even if a link changes after validation.
	info, err := s.root.Stat(rel)
	if err != nil {
		return "", nil, pathStatus(err)
	}
	if !info.IsDir() {
		targetType := mediaType(filepath.ToSlash(rel))
		if !info.Mode().IsRegular() || targetType == "" || mediaType(path.Clean(raw)) != targetType {
			return "", nil, http.StatusForbidden
		}
	}
	return rel, info, http.StatusOK
}
