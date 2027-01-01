// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Other forms of a file on the Shelf: a picture as JPG or PDF, a document as PDF, the PDFs there as one, and a picture or
//! PDF small enough for a form that takes no more. What is made is a new file on the Shelf; the original is only read.
//!
//! A file's name and content are not trusted. What it is, is read from its first bytes. Pictures are decoded here, in Rust,
//! with a limit on memory. The programs for the rest (Ghostscript, pdfunite, LibreOffice) run in a bubblewrap sandbox: no
//! network, no home folder, nothing they can write to but memory, a limit on that and on time; they see the file as
//! `/in/0`, never its name. Without one of them, or where the sandbox can't start, what needs it is not offered.

use std::fs::File;
use std::io::{BufReader, Cursor, Read, Write};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::time::Duration;

use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;
use image::{DynamicImage, ImageDecoder, ImageEncoder, ImageFormat, ImageReader, RgbImage};
use island_core::shelf::CAPACITY;
use log::info;
use tokio::process::Command;
use tokio::sync::{Mutex, OnceCell};
use zbus::message::Header;
use zbus::object_server::InterfaceRef;
use zbus::{Connection, fdo, interface};

use crate::caller::shell_only;
use crate::share::{Limits, free_space, hex, publish, random, sanitize};
use crate::shelf::{ShelfService, owned_dir};

/// The sizes forms and chats ask for, in bytes.
const SIZES: [u64; 3] = [500_000, 1_000_000, 2_000_000];
/// The longest it may take: LibreOffice on a long document.
const WITHIN: Duration = Duration::from_secs(180);
/// A file must say what it is within this (one on a network mount that went away hangs).
const LOOK_WITHIN: Duration = Duration::from_secs(2);
/// What a program may use: of address space, and of memory for its files (the result among them).
const MEMORY: &str = "8589934592";
const FILES: &str = "1073741824";
const UNREADABLE: &str = "It can’t be read. Is it damaged, or locked with a password?";

/// One at a time: each takes a processor and a good deal of memory.
static BUSY: Mutex<()> = Mutex::const_new(());

#[derive(Clone, Copy, Debug, PartialEq)]
enum Kind {
    Picture(ImageFormat),
    Pdf,
    Document,
}

/// What a file is, by its first bytes; an office document's (a zip or an OLE file) by its extension too.
fn kind(head: &[u8], name: &str) -> Option<Kind> {
    let ext = name.rsplit_once('.').map(|(_, ext)| ext.to_ascii_lowercase()).unwrap_or_default();
    if head.starts_with(b"%PDF-") {
        return Some(Kind::Pdf);
    }
    if head.starts_with(b"PK\x03\x04") && ["docx", "xlsx", "pptx", "odt", "ods", "odp"].contains(&ext.as_str())
        || head.starts_with(b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1") && ["doc", "xls", "ppt"].contains(&ext.as_str())
    {
        return Some(Kind::Document);
    }
    image::guess_format(head)
        .ok()
        .filter(|format| matches!(format, ImageFormat::Jpeg | ImageFormat::Png | ImageFormat::WebP))
        .map(Kind::Picture)
}

/// The kind and size of the file at `path`.
async fn look(path: &Path, name: &str) -> Option<(Kind, u64)> {
    let (path, name) = (path.to_owned(), name.to_owned());
    let look = tokio::task::spawn_blocking(move || {
        let meta = std::fs::metadata(&path).ok().filter(std::fs::Metadata::is_file)?;
        let mut head = Vec::new();
        File::open(&path).ok()?.take(16).read_to_end(&mut head).ok()?;
        Some((kind(&head, &name)?, meta.len()))
    });
    tokio::time::timeout(LOOK_WITHIN, look).await.ok()?.ok()?
}

/// What can be made of a file: `pdf`, `jpg`, `join-3` (the 3 PDFs on the Shelf as one), or a size to get under, in bytes.
fn offers(kind: Kind, size: u64, pdfs: usize, has: impl Fn(&str) -> bool) -> Vec<String> {
    let mut all = Vec::new();
    let mut shrinks = false;
    match kind {
        Kind::Picture(format) => {
            all.push("pdf".to_owned());
            if format != ImageFormat::Jpeg {
                all.push("jpg".into());
            }
            shrinks = true;
        }
        Kind::Pdf => {
            if pdfs > 1 && has("pdfunite") {
                all.push(format!("join-{pdfs}"));
            }
            shrinks = has("gs");
        }
        Kind::Document if has("soffice") => all.push("pdf".into()),
        Kind::Document => {}
    }
    if shrinks {
        all.extend(SIZES.iter().filter(|&&limit| limit < size).map(u64::to_string));
    }
    all
}

/// Whether `tool` is installed and the sandbox it would run in works here.
async fn tools() -> impl Fn(&str) -> bool {
    static BOXED: OnceCell<bool> = OnceCell::const_new();
    let boxed = *BOXED.get_or_init(|| async { in_box(&[], &["true"], Stdio::null()).await.is_ok() }).await;
    move |tool: &str| boxed && Path::new("/usr/bin").join(tool).exists()
}

/// Runs a program of /usr/bin in the sandbox with `files` as /in/0, /in/1 …, its output going to `out`.
async fn in_box(files: &[PathBuf], run: &[&str], out: Stdio) -> Result<(), &'static str> {
    let mut command = Command::new("/usr/bin/bwrap");
    command.args(["--unshare-all", "--die-with-parent", "--new-session", "--clearenv"]);
    command.args(["--setenv", "PATH", "/usr/bin", "--setenv", "HOME", "/tmp", "--setenv", "LC_ALL", "C.UTF-8"]);
    command.args(["--ro-bind", "/usr", "/usr", "--symlink", "usr/bin", "/bin", "--symlink", "usr/lib", "/lib", "--symlink", "usr/lib64", "/lib64"]);
    for path in ["/etc/fonts", "/etc/ld.so.cache", "/etc/alternatives", "/etc/libreoffice", "/var/cache/fontconfig"] {
        command.args(["--ro-bind-try", path, path]);
    }
    command.args(["--proc", "/proc", "--dev", "/dev", "--size", FILES, "--tmpfs", "/tmp", "--chdir", "/tmp"]);
    for (n, file) in files.iter().enumerate() {
        // Absolute, so never taken for an option.
        command.arg("--ro-bind").arg(file).arg(format!("/in/{n}"));
    }
    command.args(["--", "prlimit", &format!("--as={MEMORY}"), "--"]).args(run);
    command.stdin(Stdio::null()).stdout(out).stderr(Stdio::null()).kill_on_drop(true);
    match command.status().await {
        Ok(status) if status.success() => Ok(()),
        status => {
            info!("convert: {} ended with {status:?}", run[0]);
            Err(UNREADABLE)
        }
    }
}

/// As `in_box`, for a program that writes /tmp/0.pdf: that becomes `part`.
async fn to_pdf(files: &[PathBuf], run: &[&str], part: &Path) -> Result<(), &'static str> {
    let out = create(part).map_err(|_| "It couldn’t be saved")?;
    let mut all = vec!["sh", "-c", r#""$@" > /dev/null && cat /tmp/0.pdf"#, "sh"];
    all.extend(run);
    in_box(files, &all, out.into()).await?;
    let mut head = Vec::new();
    let read = File::open(part).and_then(|file| file.take(5).read_to_end(&mut head));
    if read.is_ok() && head == b"%PDF-" { Ok(()) } else { Err(UNREADABLE) }
}

/// A PDF's pictures at ever fewer dots per inch, until it is small enough. Stops at an error: of a damaged or locked PDF
/// Ghostscript would otherwise make an empty page and call it done.
async fn shrink_pdf(file: &Path, limit: u64, part: &Path) -> Result<(), &'static str> {
    for dpi in ["150", "100", "72", "50"] {
        let _ = std::fs::remove_file(part);
        let (colour, gray) = (format!("-dColorImageResolution={dpi}"), format!("-dGrayImageResolution={dpi}"));
        let gs = [
            "gs", "-q", "-dSAFER", "-dBATCH", "-dNOPAUSE", "-dPDFSTOPONERROR", "-sDEVICE=pdfwrite", "-dPDFSETTINGS=/ebook", &colour, &gray,
            "-dColorImageDownsampleThreshold=1", "-dGrayImageDownsampleThreshold=1", "-sOutputFile=/tmp/0.pdf", "/in/0",
        ];
        to_pdf(&[file.to_owned()], &gs, part).await?;
        if std::fs::metadata(part).is_ok_and(|meta| meta.len() < limit) {
            return Ok(());
        }
    }
    Err("It can’t be made that small")
}

/// A picture, upright and on white where it is see-through, with its colour profile.
struct Picture {
    image: DynamicImage,
    profile: Option<Vec<u8>>,
}

fn open_picture(path: &Path, format: ImageFormat) -> Result<Picture, &'static str> {
    let failed = |error: image::ImageError| match error {
        image::ImageError::Limits(_) => "The picture is too large",
        _ => UNREADABLE,
    };
    let mut decoder = ImageReader::with_format(BufReader::new(File::open(path).map_err(|_| UNREADABLE)?), format).into_decoder().map_err(failed)?;
    // image's own limits, half a gigabyte once decoded, which only its `decode` applies by itself.
    let mut limits = image::Limits::default();
    limits.reserve(decoder.total_bytes()).map_err(failed)?;
    decoder.set_limits(limits).map_err(failed)?;
    let orientation = decoder.orientation().map_err(failed)?;
    let profile = decoder.icc_profile().map_err(failed)?;
    let mut image = DynamicImage::from_decoder(decoder).map_err(failed)?;
    image.apply_orientation(orientation);
    if image.color().has_alpha() {
        let see_through = image.to_rgba8();
        image = RgbImage::from_fn(image.width(), image.height(), |x, y| {
            let [r, g, b, a] = see_through.get_pixel(x, y).0.map(u32::from);
            image::Rgb([r, g, b].map(|c| ((c * a + 255 * (255 - a)) / 255) as u8))
        })
        .into();
    }
    Ok(Picture { image: image.into_rgb8().into(), profile })
}

/// As a JPEG. What the original said of itself (where it was taken, with what) stays behind.
fn jpeg(picture: &Picture, image: &DynamicImage, quality: u8) -> Result<Vec<u8>, &'static str> {
    let mut out = Cursor::new(Vec::new());
    let mut encoder = JpegEncoder::new_with_quality(&mut out, quality);
    if let Some(profile) = &picture.profile {
        let _ = encoder.set_icc_profile(profile.clone());
    }
    image.write_with_encoder(encoder).map_err(|_| "The picture is too large")?;
    Ok(out.into_inner())
}

/// The best JPEG under `limit` bytes: at less quality first, then smaller.
fn shrink_picture(picture: &Picture, limit: u64) -> Result<Vec<u8>, &'static str> {
    for edge in [4000, 2800, 2000, 1400, 1000, 700] {
        let smaller = (picture.image.width().max(picture.image.height()) > edge).then(|| picture.image.resize(edge, edge, FilterType::CatmullRom));
        for quality in [85, 70, 55] {
            let bytes = jpeg(picture, smaller.as_ref().unwrap_or(&picture.image), quality)?;
            if (bytes.len() as u64) < limit {
                return Ok(bytes);
            }
        }
    }
    Err("It can’t be made that small")
}

/// A PDF of one page, all of it the picture, as long as an A4 sheet.
/// shortcut: a PDF reader passes over the colour profile inside a JPEG, so a wide-gamut photo looks a little duller; write
/// it as an ICCBased colour space if that is missed.
fn pdf_of(jpeg: &[u8], width: u32, height: u32) -> Vec<u8> {
    let scale = 842.0 / f64::from(width.max(height));
    let (w, h) = (f64::from(width) * scale, f64::from(height) * scale);
    let draw = format!("q {w:.2} 0 0 {h:.2} 0 0 cm /I Do Q");
    let objects: [Vec<u8>; 5] = [
        b"<</Type/Catalog/Pages 2 0 R>>".to_vec(),
        b"<</Type/Pages/Kids[3 0 R]/Count 1>>".to_vec(),
        format!("<</Type/Page/Parent 2 0 R/MediaBox[0 0 {w:.2} {h:.2}]/Resources<</XObject<</I 4 0 R>>>>/Contents 5 0 R>>").into_bytes(),
        [
            format!("<</Type/XObject/Subtype/Image/Width {width}/Height {height}/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length {}>>\nstream\n", jpeg.len()).as_bytes(),
            jpeg,
            b"\nendstream",
        ]
        .concat(),
        format!("<</Length {}>>\nstream\n{draw}\nendstream", draw.len()).into_bytes(),
    ];
    let mut pdf = b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n".to_vec();
    let mut table = String::from("xref\n0 6\n0000000000 65535 f \n");
    for (n, object) in objects.iter().enumerate() {
        table.push_str(&format!("{:010} 00000 n \n", pdf.len()));
        pdf.extend([format!("{} 0 obj\n", n + 1).as_bytes(), object, b"\nendobj\n"].concat());
    }
    let start = pdf.len();
    pdf.extend(format!("{table}trailer\n<</Size 6/Root 1 0 R>>\nstartxref\n{start}\n%%EOF\n").into_bytes());
    pdf
}

/// A new, private file: never one already there.
fn create(path: &Path) -> std::io::Result<File> {
    use std::os::unix::fs::OpenOptionsExt;
    File::options().write(true).create_new(true).mode(0o600).open(path)
}

/// What the file made is called: after the original, and a size it is under.
fn name_for(original: &str, what: &str, kind: Kind) -> String {
    let original = sanitize(original);
    let stem = original.rsplit_once('.').map_or(original.as_str(), |(stem, _)| stem);
    sanitize(&match (what, kind) {
        ("jpg", _) => format!("{stem}.jpg"),
        ("pdf", _) => format!("{stem}.pdf"),
        (join, _) if join.starts_with("join") => format!("{stem} joined.pdf"),
        (size, kind) => {
            let ext = if kind == Kind::Pdf { "pdf" } else { "jpg" };
            let size = if size == "500000" { "500 KB".into() } else { format!("{} MB", &size[..1]) };
            format!("{stem} under {size}.{ext}")
        }
    })
}

/// Makes `what` of the file at `path` in `part`; `pdfs` are the PDFs to join.
async fn make(path: &Path, kind: Kind, what: &str, pdfs: &[PathBuf], part: &Path) -> Result<(), &'static str> {
    let limit = what.parse::<u64>().ok();
    match (kind, limit) {
        (Kind::Picture(format), _) => {
            let (path, part, pdf) = (path.to_owned(), part.to_owned(), what == "pdf");
            let made = tokio::task::spawn_blocking(move || {
                let picture = open_picture(&path, format)?;
                let bytes = match limit {
                    Some(limit) => shrink_picture(&picture, limit)?,
                    None => jpeg(&picture, &picture.image, 90)?,
                };
                let bytes = if pdf { pdf_of(&bytes, picture.image.width(), picture.image.height()) } else { bytes };
                create(&part).and_then(|mut file| file.write_all(&bytes)).map_err(|_| "It couldn’t be saved")
            });
            // A picture that makes the decoder panic ends here.
            made.await.unwrap_or(Err(UNREADABLE))
        }
        (Kind::Pdf, Some(limit)) => shrink_pdf(path, limit, part).await,
        (Kind::Pdf, None) => {
            let names: Vec<String> = (0..pdfs.len()).map(|n| format!("/in/{n}")).collect();
            let mut run = vec!["pdfunite"];
            run.extend(names.iter().map(String::as_str));
            run.push("/tmp/0.pdf");
            to_pdf(pdfs, &run, part).await
        }
        (Kind::Document, _) => {
            let run = ["soffice", "-env:UserInstallation=file:///tmp/profile", "--headless", "--norestore", "--convert-to", "pdf", "--outdir", "/tmp", "/in/0"];
            to_pdf(&[path.to_owned()], &run, part).await
        }
    }
}

pub struct ConvertService {
    pub shelf: InterfaceRef<ShelfService>,
}

impl ConvertService {
    /// The file at `uri` on the Shelf: its path, name, kind, what can be made of it, and the PDFs there, first put first.
    async fn about(&self, uri: &str) -> Option<(PathBuf, String, Kind, Vec<String>, Vec<PathBuf>)> {
        let items = self.shelf.get().await.answering();
        let (mut found, mut pdfs) = (None, Vec::new());
        for item in &items {
            let Some(path) = crate::uri::to_path(&item.uri) else { continue };
            let Some((kind, size)) = look(&path, &item.name).await else { continue };
            if kind == Kind::Pdf {
                pdfs.push((item.added_at_ms, path.clone()));
            }
            if item.uri == uri {
                found = Some((path, item.name.clone(), kind, size));
            }
        }
        pdfs.sort();
        let (path, name, kind, size) = found?;
        let offers = offers(kind, size, pdfs.len(), tools().await);
        Some((path, name, kind, offers, pdfs.into_iter().map(|(_, path)| path).collect()))
    }

    async fn made(&self, uri: &str, what: &str) -> Result<String, &'static str> {
        let Ok(_busy) = BUSY.try_lock() else { return Err("One at a time: another file is being made") };
        let (path, name, kind, _, pdfs) =
            self.about(uri).await.filter(|(_, _, _, offers, _)| offers.iter().any(|offer| offer == what)).ok_or("That can’t be made of this file")?;
        if self.shelf.get().await.answering().len() >= CAPACITY {
            return Err("The Shelf is full. Take a file out first");
        }
        let dir = owned_dir();
        crate::store::create_private_dir(&dir).map_err(|_| "It couldn’t be saved")?;
        if free_space(&dir).is_some_and(|free| free < Limits::default().keep_free) {
            return Err("The disk is almost full");
        }
        // Named as a phone's: what a crash leaves is deleted at the next start (shelf.rs).
        let part = dir.join(format!(".phone-{}.part", hex(&random::<8>())));
        // Given up, a program is killed with its sandbox.
        let landed = match tokio::time::timeout(WITHIN, make(&path, kind, what, &pdfs, &part)).await {
            Ok(Ok(())) => publish(&part, &dir, &name_for(&name, what, kind)).map_err(|_| "It couldn’t be saved"),
            Ok(Err(why)) => Err(why),
            Err(_) => Err("It took too long"),
        };
        let landed = match landed {
            Ok(path) => path,
            Err(why) => {
                let _ = std::fs::remove_file(&part);
                return Err(why);
            }
        };
        if !self.shelf.get_mut().await.add_received(&landed, self.shelf.signal_emitter()).await {
            let _ = std::fs::remove_file(&landed);
            return Err("The Shelf is full. Take a file out first");
        }
        Ok(landed.file_name().unwrap_or_default().to_string_lossy().into_owned())
    }
}

#[interface(name = "org.niro.island.Convert1")]
impl ConvertService {
    /// What can be made of the file at `uri` on the Shelf with what is installed: a JSON list for `Make`. GNOME Shell only.
    async fn offers(&self, uri: &str, #[zbus(header)] header: Header<'_>, #[zbus(connection)] connection: &Connection) -> fdo::Result<String> {
        shell_only(connection, &header).await?;
        let offers = self.about(uri).await.map(|(_, _, _, offers, _)| offers).unwrap_or_default();
        Ok(serde_json::to_string(&offers).expect("strings"))
    }

    /// Makes one of them, `what`, and returns the name of the new file on the Shelf; it may take minutes. `Failed` says
    /// why it couldn't, in words for the user. GNOME Shell only.
    async fn make(&self, uri: &str, what: &str, #[zbus(header)] header: Header<'_>, #[zbus(connection)] connection: &Connection) -> fdo::Result<String> {
        shell_only(connection, &header).await?;
        self.made(uri, what).await.map_err(|why| fdo::Error::Failed(why.into()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const JPEG: Kind = Kind::Picture(ImageFormat::Jpeg);
    const PNG: Kind = Kind::Picture(ImageFormat::Png);

    /// A folder of a test's own, gone with it.
    struct Folder(PathBuf);

    impl Folder {
        fn new() -> Folder {
            let dir = std::env::temp_dir().join(format!("niro-convert-{}", hex(&random::<8>())));
            std::fs::create_dir(&dir).unwrap();
            Folder(dir)
        }

        fn file(&self, name: &str, bytes: &[u8]) -> PathBuf {
            let path = self.0.join(name);
            std::fs::write(&path, bytes).unwrap();
            path
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    /// A picture nothing makes small: each dot its own colour.
    fn noise(width: u32, height: u32) -> DynamicImage {
        let mut seed = 1u32;
        RgbImage::from_fn(width, height, |_, _| {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            image::Rgb([(seed >> 24) as u8, (seed >> 16) as u8, (seed >> 8) as u8])
        })
        .into()
    }

    fn encoded(image: &DynamicImage, format: ImageFormat) -> Vec<u8> {
        let mut out = Cursor::new(Vec::new());
        image.write_to(&mut out, format).unwrap();
        out.into_inner()
    }

    #[test]
    fn a_file_is_what_its_first_bytes_say() {
        assert_eq!(kind(b"\xff\xd8\xff\xe0", "a.pdf"), Some(JPEG));
        assert_eq!(kind(b"\x89PNG\r\n\x1a\n", "a"), Some(PNG));
        assert_eq!(kind(b"%PDF-1.7", "a.jpg"), Some(Kind::Pdf));
        assert_eq!(kind(b"PK\x03\x04", "Surat.DOCX"), Some(Kind::Document));
        assert_eq!(kind(b"PK\x03\x04", "a.zip"), None);
        // What Ghostscript or an SVG reader would run is none of them, whatever it is called.
        assert_eq!(kind(b"%!PS-Adobe-3.0", "a.pdf"), None);
        assert_eq!(kind(b"<svg xmlns=", "a.png"), None);
        assert_eq!(kind(b"", "a.docx"), None);
    }

    #[test]
    fn only_what_can_be_done_is_offered() {
        let all = |_: &str| true;
        let none = |_: &str| false;
        assert_eq!(offers(JPEG, 1_500_000, 0, none), ["pdf", "500000", "1000000"]);
        assert_eq!(offers(PNG, 400_000, 0, none), ["pdf", "jpg"]);
        assert_eq!(offers(Kind::Pdf, 9_000_000, 2, all), ["join-2", "500000", "1000000", "2000000"]);
        assert_eq!(offers(Kind::Pdf, 9_000_000, 1, |tool| tool == "pdfunite"), [""; 0]);
        assert_eq!(offers(Kind::Document, 9_000_000, 0, all), ["pdf"]);
        assert_eq!(offers(Kind::Document, 9_000_000, 0, none), [""; 0]);
    }

    #[test]
    fn it_is_called_after_the_original() {
        assert_eq!(name_for("foto.pantai.png", "jpg", PNG), "foto.pantai.jpg");
        assert_eq!(name_for("foto.png", "500000", PNG), "foto under 500 KB.jpg");
        assert_eq!(name_for("Laporan.pdf", "2000000", Kind::Pdf), "Laporan under 2 MB.pdf");
        assert_eq!(name_for("Laporan", "join-3", Kind::Pdf), "Laporan joined.pdf");
        assert_eq!(name_for("../../.bashrc", "pdf", Kind::Document), "bashrc.pdf");
    }

    #[test]
    fn a_picture_is_upright_on_white_and_within_limits() {
        let dir = Folder::new();
        // Taken on its side: as the phone's camera writes it (Exif orientation 6).
        let mut sideways = encoded(&noise(40, 20), ImageFormat::Jpeg);
        let exif = b"\xff\xe1\x00\x22Exif\0\0II*\0\x08\0\0\0\x01\0\x12\x01\x03\0\x01\0\0\0\x06\0\0\0\0\0\0\0";
        sideways.splice(2..2, exif.iter().copied());
        let picture = open_picture(&dir.file("a.jpg", &sideways), ImageFormat::Jpeg).unwrap();
        assert_eq!((picture.image.width(), picture.image.height()), (20, 40));

        let clear = DynamicImage::ImageRgba8(image::RgbaImage::from_pixel(4, 4, image::Rgba([0, 0, 0, 0])));
        let picture = open_picture(&dir.file("a.png", &encoded(&clear, ImageFormat::Png)), ImageFormat::Png).unwrap();
        assert_eq!(picture.image.to_rgb8().get_pixel(1, 1).0, [255, 255, 255]);

        // A few bytes that say they are 60,000 dots square: 10 GB once decoded.
        let bomb = b"\x89\x50\x4e\x47\x0d\x0a\x1a\x0a\x00\x00\x00\x0d\x49\x48\x44\x52\x00\x00\xea\x60\x00\x00\xea\x60\x08\x02\x00\x00\x00\x0f\xb0\xe2\x15\x00\x00\x00\x0c\x49\x44\x41\x54\x78\x9c\x63\x60\xa0\x3d\x00\x00\x00\x64\x00\x01\x86\x64\x3c\x35\x00\x00\x00\x00\x49\x45\x4e\x44\xae\x42\x60\x82";
        assert_eq!(open_picture(&dir.file("b.png", bomb), ImageFormat::Png).err(), Some("The picture is too large"));
        assert_eq!(open_picture(&dir.file("c.png", b"\x89PNG\r\n\x1a\nno"), ImageFormat::Png).err(), Some(UNREADABLE));
    }

    #[test]
    fn a_picture_gets_under_the_size_or_says_it_cannot() {
        let picture = Picture { image: noise(800, 600), profile: None };
        let small = shrink_picture(&picture, 500_000).unwrap();
        assert!(small.len() < 500_000 && image::load_from_memory_with_format(&small, ImageFormat::Jpeg).is_ok());
        assert_eq!(shrink_picture(&picture, 1000).err(), Some("It can’t be made that small"));
    }

    /// With the programs themselves, where they are installed.
    #[tokio::test]
    async fn the_programs_work_in_their_box() {
        let has = tools().await;
        if !["gs", "pdfunite"].iter().all(|tool| has(tool)) {
            eprintln!("skipped: no Ghostscript, pdfunite or sandbox here");
            return;
        }
        let dir = Folder::new();
        let inside = "test ! -e /home && test ! -e /etc/passwd && ! touch /usr/x /in/0 && test $(ls /sys/class/net 2>/dev/null | wc -l) = 0";
        let secret = dir.file("-dNOSAFER; $(touch x) 'a'.txt", b"kept");
        in_box(std::slice::from_ref(&secret), &["sh", "-c", inside], Stdio::null()).await.unwrap();
        assert_eq!(std::fs::read(&secret).unwrap(), b"kept");

        // One that takes too long is gone with its sandbox.
        let slow = in_box(&[], &["sleep", "4713.25"], Stdio::null());
        let running = || {
            let all = std::fs::read_dir("/proc").unwrap().flatten().filter_map(|p| std::fs::read(p.path().join("cmdline")).ok());
            all.filter(|line| line == b"sleep\x004713.25\0").count()
        };
        let seen = async {
            while running() == 0 {
                tokio::time::sleep(Duration::from_millis(20)).await;
            }
        };
        tokio::select! {
            _ = slow => panic!("it ended by itself"),
            () = seen => {}
        }
        for _ in 0..50 {
            if running() == 0 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        assert_eq!(running(), 0);

        let picture = dir.file("-o foto.jpg", &encoded(&noise(800, 600), ImageFormat::Jpeg));
        let one = dir.0.join("-sDEVICE=x %d.pdf");
        make(&picture, JPEG, "pdf", &[], &one).await.unwrap();
        let before = std::fs::read(&one).unwrap();
        let joined = dir.0.join("joined");
        make(&one, Kind::Pdf, "join-2", &[one.clone(), one.clone()], &joined).await.unwrap();
        assert!(std::fs::metadata(&joined).unwrap().len() > before.len() as u64);
        let small = dir.0.join("small");
        make(&joined, Kind::Pdf, "1000000", &[], &small).await.unwrap();
        assert!(std::fs::metadata(&small).unwrap().len() < 1_000_000);
        assert_eq!(std::fs::read(&one).unwrap(), before, "the original is only read");

        let broken = dir.file("broken.pdf", b"%PDF-1.4 nothing");
        assert_eq!(make(&broken, Kind::Pdf, "500000", &[], &dir.0.join("x")).await, Err(UNREADABLE));
        // Never over a file that is there.
        assert!(make(&picture, JPEG, "pdf", &[], &one).await.is_err());
    }
}
