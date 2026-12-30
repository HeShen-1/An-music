package main

import (
	"errors"
	"fmt"
	"os"
	"slices"
	"sync"
)

type shareStore struct {
	mu             sync.RWMutex
	filename       string
	cfg            config
	startupWarning error
	roots          map[string]*sandbox // alias -> active root, excluding unavailable drives
}

// Explicit CLI paths replace the saved list. The GUI adds dropped paths
// separately, so an unplugged drive never erases the user's configuration.
func openStore(filename string, c config, dirs []string) (*shareStore, error) {
	s := &shareStore{filename: filename, cfg: c, roots: make(map[string]*sandbox)}
	if len(dirs) > 0 {
		s.cfg.Folders = nil
		for _, dir := range dirs {
			if err := s.attach(dir); err != nil {
				s.close()
				return nil, err
			}
		}
	} else {
		s.cfg.Folders = slices.Clone(c.Folders)
		for i, f := range s.cfg.Folders {
			box, err := openSavedSandbox(f)
			if err == nil {
				s.roots[f.Name] = box
				if s.cfg.Folders[i].Identity == "" && box.identity != "" {
					s.cfg.Folders[i].Identity = box.identity
				}
			}
		}
	}
	if err := s.save(s.cfg); err != nil {
		if c.identityPending || foldersChangedBeyondIdentityBackfill(c.Folders, s.cfg.Folders) || !configLockError(err) {
			s.close()
			return nil, err
		}
		s.startupWarning = fmt.Errorf("警告：无法更新上次共享目录，将继续使用已加载的配置。%w", err)
	}
	return s, nil
}

func foldersChangedBeyondIdentityBackfill(old, cur []sharedFolder) bool {
	if len(old) != len(cur) {
		return true
	}
	for i := range old {
		if old[i].Name != cur[i].Name || old[i].Path != cur[i].Path {
			return true
		}
		if old[i].Identity != "" && old[i].Identity != cur[i].Identity {
			return true
		}
	}
	return false
}

// Mutations publish only after the atomic config write succeeds.
func (s *shareStore) save(c config) error {
	c.LastDir = ""
	if len(c.Folders) > 0 {
		c.LastDir = c.Folders[0].Path
	}
	if err := c.save(s.filename); err != nil {
		return fmt.Errorf("保存配置失败：%w", err)
	}
	c.identityPending = false
	s.cfg = c
	return nil
}

func (s *shareStore) attach(dir string) error {
	if dir == "" {
		return errors.New("文件夹路径为空")
	}
	box, err := openSandbox(dir)
	if err != nil {
		return err
	}
	return s.attachOpened(box)
}

func (s *shareStore) attachOpened(box *sandbox) error {
	for i, f := range s.cfg.Folders {
		same := sameCanonicalPath(f.Path, box.dir) ||
			(f.Identity != "" && box.identity != "" && f.Identity == box.identity)
		if same {
			if s.roots[f.Name] == nil {
				s.roots[f.Name] = box
				if box.identity != "" && s.cfg.Folders[i].Identity != box.identity {
					s.cfg.Folders = slices.Clone(s.cfg.Folders)
					s.cfg.Folders[i].Identity = box.identity
				}
			} else {
				box.release()
			}
			return nil
		}
	}
	name := folderAlias(box.dir, s.cfg.Folders)
	s.roots[name] = box
	s.cfg.Folders = append(s.cfg.Folders, sharedFolder{Name: name, Path: box.dir, Identity: box.identity})
	return nil
}

func (s *shareStore) addDirs(paths []string) error {
	var failures []error
	for _, dir := range paths {
		if err := s.add(dir); err != nil {
			failures = append(failures, err)
		}
	}
	return errors.Join(failures...)
}

func (s *shareStore) add(dir string) error {
	if dir == "" {
		return errors.New("文件夹路径为空")
	}
	// Resolve path and open root before taking the store write lock so offline
	// or slow network directories never stall concurrent HTTP requests.
	box, err := openSandbox(dir)
	if err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	old := s.cfg
	oldFolders := slices.Clone(old.Folders)
	hadActive := make(map[string]bool, len(s.roots))
	for name := range s.roots {
		hadActive[name] = true
	}
	if err := s.attachOpened(box); err != nil {
		box.release()
		return err
	}
	if slices.Equal(oldFolders, s.cfg.Folders) {
		return nil
	}
	if err := s.save(s.cfg); err != nil {
		for name, b := range s.roots {
			if !hadActive[name] {
				b.release()
				delete(s.roots, name)
			}
		}
		s.cfg = old
		s.cfg.Folders = oldFolders
		return err
	}
	return nil
}

func (s *shareStore) rename(name, alias string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.cfg
	c.Folders = slices.Clone(c.Folders)
	i := slices.IndexFunc(c.Folders, func(f sharedFolder) bool { return f.Name == name })
	if i < 0 {
		return os.ErrNotExist
	}
	c.Folders[i].Name = ""
	if !validAlias(alias, c.Folders) {
		return errors.New("别名不能为空、重复、以点开头或包含路径分隔符、冒号及控制字符")
	}
	c.Folders[i].Name = alias
	if err := s.save(c); err != nil {
		return err
	}
	if box := s.roots[name]; box != nil {
		delete(s.roots, name)
		s.roots[alias] = box
	}
	return nil
}

func (s *shareStore) remove(name string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.cfg
	c.Folders = slices.DeleteFunc(slices.Clone(c.Folders), func(f sharedFolder) bool { return f.Name == name })
	if len(c.Folders) == len(s.cfg.Folders) {
		return os.ErrNotExist
	}
	if err := s.save(c); err != nil {
		return err
	}
	if box := s.roots[name]; box != nil {
		delete(s.roots, name)
		box.release()
	}
	return nil
}

func (s *shareStore) folders() []sharedFolder {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return slices.Clone(s.cfg.Folders)
}

func (s *shareStore) active() []string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var names []string
	for _, f := range s.cfg.Folders {
		if s.roots[f.Name] != nil {
			names = append(names, f.Name)
		}
	}
	return names
}

func (s *shareStore) acquire(name string) *sandbox {
	s.mu.RLock()
	defer s.mu.RUnlock()
	box := s.roots[name]
	if box != nil {
		box.refs.Add(1)
	}
	return box
}

func (s *shareStore) close() {
	s.mu.Lock()
	defer s.mu.Unlock()
	for name, box := range s.roots {
		delete(s.roots, name)
		box.release()
	}
}
