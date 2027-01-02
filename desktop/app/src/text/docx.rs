//! Pure-Rust DOCX exporter with proper Bangla complex-script (`w:cs`)
//! and `w:lang w:bidi="bn-BD"` metadata so Word & LibreOffice shape Bangla cleanly.

use std::io::{Cursor, Write};

use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use shuno_core::Paragraph;

pub fn sanitize_filename(raw: &str) -> String {
    let forbidden = ['<', '>', ':', '"', '/', '\\', '|', '?', '*'];
    let cleaned: String = raw
        .chars()
        .map(|c| if forbidden.contains(&c) || c.is_control() { '_' } else { c })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() {
        "shuno-transcript".to_string()
    } else {
        trimmed.to_string()
    }
}

fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

fn format_mmss(ms: u32) -> String {
    let secs = ms / 1000;
    let m = secs / 60;
    let s = secs % 60;
    format!("{m:02}:{s:02}")
}

pub fn build_docx(
    title: &str,
    date_label: &str,
    paragraphs: &[Paragraph],
    include_times: bool,
    include_speakers: bool,
) -> Result<Vec<u8>, String> {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

        zip.start_file("[Content_Types].xml", opts)
            .map_err(|e| e.to_string())?;
        zip.write_all(
            br#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"#,
        )
        .map_err(|e| e.to_string())?;

        zip.start_file("_rels/.rels", opts)
            .map_err(|e| e.to_string())?;
        zip.write_all(
            br#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"#,
        )
        .map_err(|e| e.to_string())?;

        let mut doc = String::from(
            r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
"#,
        );

        // Title paragraph
        doc.push_str(&format!(
            r#"    <w:p>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Nirmala UI" w:hAnsi="Nirmala UI" w:cs="Nirmala UI"/>
          <w:b/><w:bCs/>
          <w:sz w:val="36"/><w:szCs w:val="36"/>
          <w:lang w:val="en-US" w:bidi="bn-BD"/>
        </w:rPr>
        <w:t xml:space="preserve">{}</w:t>
      </w:r>
    </w:p>
"#,
            xml_escape(title)
        ));

        // Date subtitle
        if !date_label.is_empty() {
            doc.push_str(&format!(
                r#"    <w:p>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Nirmala UI" w:hAnsi="Nirmala UI" w:cs="Nirmala UI"/>
          <w:color w:val="52665E"/>
          <w:sz w:val="20"/><w:szCs w:val="20"/>
          <w:lang w:val="en-US" w:bidi="bn-BD"/>
        </w:rPr>
        <w:t xml:space="preserve">{}</w:t>
      </w:r>
    </w:p>
"#,
                xml_escape(date_label)
            ));
        }

        for p in paragraphs {
            doc.push_str("    <w:p>\n");
            if include_speakers
                && let Some(ref sp) = p.speaker
                && !sp.is_empty()
            {
                doc.push_str(&format!(
                    r#"      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Nirmala UI" w:hAnsi="Nirmala UI" w:cs="Nirmala UI"/>
          <w:b/><w:bCs/>
          <w:color w:val="0B6B52"/>
          <w:lang w:val="en-US" w:bidi="bn-BD"/>
        </w:rPr>
        <w:t xml:space="preserve">{}: </w:t>
      </w:r>
"#,
                    xml_escape(sp)
                ));
            }
            if include_times {
                doc.push_str(&format!(
                    r#"      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Nirmala UI" w:hAnsi="Nirmala UI" w:cs="Nirmala UI"/>
          <w:color w:val="52665E"/>
          <w:sz w:val="18"/><w:szCs w:val="18"/>
          <w:lang w:val="en-US" w:bidi="bn-BD"/>
        </w:rPr>
        <w:t xml:space="preserve">[{}] </w:t>
      </w:r>
"#,
                    format_mmss(p.start_ms)
                ));
            }
            doc.push_str(&format!(
                r#"      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Nirmala UI" w:hAnsi="Nirmala UI" w:cs="Nirmala UI"/>
          <w:sz w:val="22"/><w:szCs w:val="22"/>
          <w:lang w:val="en-US" w:bidi="bn-BD"/>
        </w:rPr>
        <w:t xml:space="preserve">{}</w:t>
      </w:r>
    </w:p>
"#,
                xml_escape(&p.text)
            ));
        }

        doc.push_str("  </w:body>\n</w:document>\n");
        zip.start_file("word/document.xml", opts)
            .map_err(|e| e.to_string())?;
        zip.write_all(doc.as_bytes()).map_err(|e| e.to_string())?;
        zip.finish().map_err(|e| e.to_string())?;
    }
    Ok(buf.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn docx_contains_bangla_bidi_and_escapes_xml() {
        let p = vec![Paragraph {
            start_ms: 12_000,
            end_ms: 18_000,
            speaker: Some("তুমি".into()),
            text: "ডিজাইন <শেষ> & পরীক্ষা".into(),
        }];
        let bytes = build_docx("নকশার মিটিং", "1 Jan 2027", &p, true, true).unwrap();
        assert!(bytes.starts_with(b"PK"));
        let mut archive = zip::ZipArchive::new(Cursor::new(bytes)).unwrap();
        let mut xml = String::new();
        std::io::Read::read_to_string(&mut archive.by_name("word/document.xml").unwrap(), &mut xml)
            .unwrap();
        assert!(xml.contains(r#"w:bidi="bn-BD""#));
        assert!(xml.contains("Nirmala UI"));
        assert!(xml.contains("&lt;শেষ&gt; &amp; পরীক্ষা"));
    }

    #[test]
    fn filename_sanitization() {
        assert_eq!(sanitize_filename("নকশার: মিটিং/1?"), "নকশার_ মিটিং_1_");
    }
}
