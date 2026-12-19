//! resources.gpak: u32 count, then count x { u16 length, name, u32 size }, then the files back to back in that order.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{self, BufReader, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

pub struct Gpak {
    path: PathBuf,
    pub files: BTreeMap<String, (u64, u32)>,
}

impl Gpak {
    pub fn open(path: &Path) -> io::Result<Self> {
        let mut f = BufReader::new(File::open(path)?);
        let u32le = |f: &mut BufReader<File>| -> io::Result<u32> {
            let mut b = [0; 4];
            f.read_exact(&mut b)?;
            Ok(u32::from_le_bytes(b))
        };
        let n = u32le(&mut f)?;
        if n > 1 << 20 {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "not a gpak"));
        }
        let mut list = Vec::with_capacity(n as usize);
        for _ in 0..n {
            let mut l = [0; 2];
            f.read_exact(&mut l)?;
            let mut name = vec![0; u16::from_le_bytes(l) as usize];
            f.read_exact(&mut name)?;
            list.push((String::from_utf8_lossy(&name).into_owned(), u32le(&mut f)?));
        }
        let mut off = f.stream_position()?;
        let mut files = BTreeMap::new();
        for (name, size) in list {
            files.insert(name, (off, size));
            off += size as u64;
        }
        Ok(Self { path: path.into(), files })
    }

    pub fn read(&self, name: &str) -> Result<Vec<u8>, String> {
        let &(off, size) = self.files.get(name).ok_or_else(|| format!("{name} is not in resources.gpak"))?;
        let mut v = vec![0; size as usize];
        let mut f = File::open(&self.path).map_err(|e| e.to_string())?;
        f.seek(SeekFrom::Start(off)).and_then(|_| f.read_exact(&mut v)).map_err(|e| format!("{name}: {e}"))?;
        Ok(v)
    }

    /// A text file, without its byte order mark.
    pub fn text(&self, name: &str) -> Result<String, String> {
        Ok(String::from_utf8_lossy(&self.read(name)?).trim_start_matches('\u{feff}').to_string())
    }

    /// Files `<dir><name><ext>`, sorted, without entering subfolders.
    pub fn dir(&self, dir: &str, ext: &str) -> Vec<String> {
        self.files.range(dir.to_string()..).map(|e| e.0).take_while(|n| n.starts_with(dir))
            .filter(|n| n.ends_with(ext) && !n[dir.len()..].contains('/')).cloned().collect()
    }
}
