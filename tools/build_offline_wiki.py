#!/usr/bin/env python3
"""Build offline single-file HTML Wiki from docs/wiki/*.md into app/src/main/assets/wiki/index.html."""

from __future__ import annotations

import html
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WIKI_DIR = ROOT / "docs" / "wiki"
OUT_DIR = ROOT / "app" / "src" / "main" / "assets" / "wiki"
OUT_IMG_DIR = OUT_DIR / "images"
OUT_HTML = OUT_DIR / "index.html"

PAGES = [
    ("home", "入门总览", "README.md"),
    ("schema", "方案与词典", "schema-guide.md"),
    ("theme", "主题与配色", "theme-guide.md"),
    ("keyboard", "键盘布局", "keyboard-guide.md"),
]

LINK_MAP = {
    "README.md": "#tab-home",
    "schema-guide.md": "#tab-schema",
    "theme-guide.md": "#tab-theme",
    "keyboard-guide.md": "#tab-keyboard",
}


def copy_wiki_image(raw_src: str) -> str:
    """Resolve relative image path from docs/wiki/, copy into assets/wiki/images/, and return relative asset src."""
    if raw_src.startswith("http://") or raw_src.startswith("https://"):
        return raw_src
    src_path = (WIKI_DIR / raw_src).resolve()
    if src_path.is_file():
        OUT_IMG_DIR.mkdir(parents=True, exist_ok=True)
        dst = OUT_IMG_DIR / src_path.name
        shutil.copy2(src_path, dst)
        return f"images/{src_path.name}"
    return raw_src


def format_inline(text: str) -> str:
    escaped = html.escape(text)

    # Inline code first (protect content inside backticks)
    code_tokens: list[str] = []

    def _save_code(m: re.Match[str]) -> str:
        code_tokens.append(f"<code>{m.group(1)}</code>")
        return f"\x00CODE{len(code_tokens) - 1}\x00"

    escaped = re.sub(r"`([^`]+)`", _save_code, escaped)

    # Images ![alt](url) before links
    def _img(m: re.Match[str]) -> str:
        alt, raw_url = m.group(1), html.unescape(m.group(2))
        resolved = html.escape(copy_wiki_image(raw_url))
        return f'<img class="inline-img" src="{resolved}" alt="{alt}">'

    escaped = re.sub(r"!\[([^\]]*)\]\(([^)]+)\)", _img, escaped)

    # Links [label](url)
    def _link(m: re.Match[str]) -> str:
        label, url = m.group(1), m.group(2)
        if url in LINK_MAP:
            tab = LINK_MAP[url].replace("#tab-", "")
            return f'<a href="{LINK_MAP[url]}" onclick="switchTab(\'{tab}\');return false;">{label}</a>'
        if url.startswith("http://") or url.startswith("https://"):
            return f'<a href="{url}">{label}</a>'
        return f"<strong>{label}</strong>"

    escaped = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", _link, escaped)
    # Bold & italic
    escaped = re.sub(r"\*\*([^*]+)\*\*", r"<strong>\1</strong>", escaped)
    escaped = re.sub(r"\*([^*]+)\*", r"<em>\1</em>", escaped)

    for idx, tok in enumerate(code_tokens):
        escaped = escaped.replace(f"\x00CODE{idx}\x00", tok)
    return escaped


def md_to_html(md: str) -> str:
    lines = md.replace("\r\n", "\n").split("\n")
    out: list[str] = []
    i = 0
    n = len(lines)

    while i < n:
        line = lines[i]
        stripped = line.strip()

        if not stripped:
            i += 1
            continue

        # Fenced code block
        if stripped.startswith("```"):
            lang = html.escape(stripped[3:].strip())
            code_lines: list[str] = []
            i += 1
            while i < n and not lines[i].strip().startswith("```"):
                code_lines.append(lines[i])
                i += 1
            i += 1  # skip closing ```
            code_body = html.escape("\n".join(code_lines))
            lang_attr = f' data-lang="{lang}"' if lang else ""
            out.append(f"<pre{lang_attr}><code>{code_body}</code></pre>")
            continue

        # Horizontal rule
        if re.match(r"^-{3,}$", stripped):
            out.append("<hr>")
            i += 1
            continue

        # Headings
        hm = re.match(r"^(#{1,4})\s+(.*)$", stripped)
        if hm:
            lvl = len(hm.group(1))
            out.append(f"<h{lvl}>{format_inline(hm.group(2).strip())}</h{lvl}>")
            i += 1
            continue

        # Standalone image block ![alt](url)
        img_m = re.match(r"^!\[([^\]]*)\]\(([^)]+)\)$", stripped)
        if img_m:
            alt_text = html.escape(img_m.group(1).strip())
            resolved_src = html.escape(copy_wiki_image(img_m.group(2).strip()))
            cap = f"<figcaption>{alt_text}</figcaption>" if alt_text else ""
            out.append(f'<figure class="wiki-figure"><img src="{resolved_src}" alt="{alt_text}">{cap}</figure>')
            i += 1
            continue

        # Blockquote / GitHub Alert
        if stripped.startswith(">"):
            bq_lines: list[str] = []
            while i < n and lines[i].strip().startswith(">"):
                bq_lines.append(re.sub(r"^>\s?", "", lines[i].strip()))
                i += 1
            alert_type = ""
            if bq_lines and re.match(r"^\[!(TIP|NOTE|IMPORTANT|WARNING|CAUTION)\]$", bq_lines[0], re.I):
                alert_type = bq_lines.pop(0).strip("[]!").lower()
            body = "<br>".join(format_inline(x) for x in bq_lines if x.strip())
            cls = f"callout callout-{alert_type}" if alert_type else "callout"
            out.append(f'<div class="{cls}">{body}</div>')
            continue

        # Markdown table
        if "|" in stripped and i + 1 < n and re.match(r"^\|?[\s:|-]+\|[\s:|-]*$", lines[i + 1].strip()):
            headers = [c.strip() for c in stripped.strip("|").split("|")]
            i += 2
            rows: list[list[str]] = []
            while i < n and "|" in lines[i] and lines[i].strip():
                rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")])
                i += 1
            tbl = ['<div class="table-wrap"><table><thead><tr>']
            tbl.extend(f"<th>{format_inline(h)}</th>" for h in headers)
            tbl.append("</tr></thead><tbody>")
            for row in rows:
                tbl.append("<tr>")
                for col_idx in range(len(headers)):
                    cell = row[col_idx] if col_idx < len(row) else ""
                    tbl.append(f"<td>{format_inline(cell)}</td>")
                tbl.append("</tr>")
            tbl.append("</tbody></table></div>")
            out.append("".join(tbl))
            continue

        # Unordered list
        if re.match(r"^[-*]\s+", stripped):
            items: list[str] = []
            while i < n and re.match(r"^\s*[-*]\s+", lines[i]):
                item_text = re.sub(r"^\s*[-*]\s+", "", lines[i])
                items.append(f"<li>{format_inline(item_text)}</li>")
                i += 1
            out.append("<ul>" + "".join(items) + "</ul>")
            continue

        # Ordered list (supports indented sub-bullets without resetting numbering)
        if re.match(r"^\d+\.\s+", stripped):
            items = []
            while i < n and re.match(r"^\s*\d+\.\s+", lines[i]):
                item_text = re.sub(r"^\s*\d+\.\s+", "", lines[i])
                i += 1
                sub_items: list[str] = []
                while i < n and re.match(r"^\s{2,}[-*]\s+", lines[i]):
                    sub_text = re.sub(r"^\s*[-*]\s+", "", lines[i])
                    sub_items.append(f"<li>{format_inline(sub_text)}</li>")
                    i += 1
                if sub_items:
                    items.append(f"<li>{format_inline(item_text)}<ul>{''.join(sub_items)}</ul></li>")
                else:
                    items.append(f"<li>{format_inline(item_text)}</li>")
            out.append("<ol>" + "".join(items) + "</ol>")
            continue

        # Paragraph
        para: list[str] = [stripped]
        i += 1
        while i < n:
            nxt = lines[i].strip()
            if (
                not nxt
                or nxt.startswith("#")
                or nxt.startswith("```")
                or nxt.startswith(">")
                or re.match(r"^-{3,}$", nxt)
                or re.match(r"^[-*]\s+", nxt)
                or re.match(r"^\d+\.\s+", nxt)
            ):
                break
            para.append(nxt)
            i += 1
        out.append("<p>" + "<br>".join(format_inline(x) for x in para) + "</p>")

    return "\n".join(out)


def build() -> None:
    tabs_html: list[str] = []
    sections_html: list[str] = []
    for idx, (tab_id, label, filename) in enumerate(PAGES):
        md_path = WIKI_DIR / filename
        if not md_path.exists():
            continue
        active = " active" if idx == 0 else ""
        tabs_html.append(
            f'<button class="tab{active}" id="btn-{tab_id}" onclick="switchTab(\'{tab_id}\')">{html.escape(label)}</button>'
        )
        body = md_to_html(md_path.read_text(encoding="utf-8"))
        sections_html.append(f'<article class="page{active}" id="page-{tab_id}">\n{body}\n</article>')

    doc = f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=yes">
<title>hkrime 用户 Wiki</title>
<style>
  :root {{
    --bg: #F2F2F7;
    --surface: #FFFFFF;
    --text: #1C1C1E;
    --sub: #6E6E73;
    --accent: #007AFF;
    --accent-soft: #EAF3FF;
    --code-bg: #F4F5F7;
    --border: #E5E5EA;
    --warn-bg: #FFF7E6;
    --warn-text: #8C5300;
  }}
  @media (prefers-color-scheme: dark) {{
    :root {{
      --bg: #000000;
      --surface: #1C1C1E;
      --text: #F2F2F7;
      --sub: #98989D;
      --accent: #0A84FF;
      --accent-soft: #1A2D45;
      --code-bg: #2C2C2E;
      --border: #38383A;
      --warn-bg: #332710;
      --warn-text: #FFD60A;
    }}
  }}
  * {{ box-sizing: border-box; -webkit-tap-highlight-color: transparent; }}
  html, body {{
    margin: 0;
    padding: 0;
    max-width: 100%;
    overflow-x: hidden;
    background: var(--bg);
    color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans CJK SC", sans-serif;
    font-size: 14px;
    line-height: 1.62;
  }}
  .tabs {{
    position: fixed;
    top: 0;
    left: 0;
    right: 0;
    z-index: 20;
    display: flex;
    gap: 8px;
    padding: 10px 14px;
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
    background: var(--bg);
    border-bottom: 1px solid var(--border);
  }}
  .tabs::-webkit-scrollbar {{ display: none; }}
  .tab {{
    flex: 0 0 auto;
    border: none;
    border-radius: 999px;
    padding: 7px 14px;
    font-size: 13px;
    font-weight: 600;
    background: var(--surface);
    color: var(--sub);
    cursor: pointer;
  }}
  .tab.active {{
    background: var(--accent);
    color: #FFFFFF;
  }}
  main {{
    max-width: 820px;
    margin: 0 auto;
    padding: 62px 14px 40px;
    overflow-x: hidden;
  }}
  .page {{
    display: none;
    background: var(--surface);
    border-radius: 16px;
    padding: 18px 16px;
  }}
  .page.active {{ display: block; }}
  h1 {{ font-size: 20px; margin: 0 0 12px; line-height: 1.3; }}
  h2 {{ font-size: 16.5px; margin: 22px 0 10px; padding-bottom: 6px; border-bottom: 1px solid var(--border); }}
  h3 {{ font-size: 14.5px; margin: 16px 0 8px; }}
  h4 {{ font-size: 13.5px; margin: 14px 0 6px; color: var(--sub); }}
  p {{ margin: 8px 0; }}
  ul, ol {{ margin: 8px 0; padding-left: 20px; }}
  li {{ margin: 4px 0; }}
  a {{ color: var(--accent); text-decoration: none; }}
  hr {{ border: none; border-top: 1px solid var(--border); margin: 16px 0; }}
  code {{
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.5px;
    background: var(--code-bg);
    padding: 1px 5px;
    border-radius: 5px;
  }}
  pre {{
    margin: 10px 0;
    padding: 12px;
    background: var(--code-bg);
    border-radius: 10px;
    overflow-x: auto;
    line-height: 1.48;
  }}
  pre code {{
    background: transparent;
    padding: 0;
    font-size: 12px;
  }}
  .callout {{
    margin: 12px 0;
    padding: 10px 12px;
    border-radius: 12px;
    background: var(--accent-soft);
    color: var(--text);
    font-size: 13px;
  }}
  .callout-warning, .callout-caution {{
    background: var(--warn-bg);
    color: var(--warn-text);
  }}
  .wiki-figure {{
    margin: 14px 0;
    padding: 8px;
    background: var(--code-bg);
    border: 1px solid var(--border);
    border-radius: 12px;
    text-align: center;
  }}
  .wiki-figure img, .inline-img {{
    display: block;
    max-width: 100%;
    width: 100%;
    height: auto;
    border-radius: 8px;
  }}
  .wiki-figure figcaption {{
    margin-top: 8px;
    font-size: 12px;
    color: var(--sub);
    line-height: 1.4;
  }}
  .table-wrap {{
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
    margin: 12px 0;
    border: 1px solid var(--border);
    border-radius: 10px;
    background: var(--surface);
  }}
  table {{
    width: 100%;
    border-collapse: collapse;
    font-size: 12.5px;
    line-height: 1.5;
  }}
  th, td {{
    padding: 8px 10px;
    border-bottom: 1px solid var(--border);
    text-align: left;
    vertical-align: top;
    word-break: break-word;
    overflow-wrap: anywhere;
  }}
  th {{
    background: var(--code-bg);
    font-weight: 600;
    color: var(--text);
  }}
  td:first-child {{
    font-weight: 500;
    min-width: 72px;
  }}
  tbody tr:nth-child(even) {{
    background: color-mix(in srgb, var(--code-bg) 45%, transparent);
  }}
  tr:last-child td {{ border-bottom: none; }}
</style>
</head>
<body>
<nav class="tabs">
  {''.join(tabs_html)}
</nav>
<main>
  {''.join(sections_html)}
</main>
<script>
function switchTab(id) {{
  document.querySelectorAll('.tab').forEach(b => b.classList.toggle('active', b.id === 'btn-' + id));
  document.querySelectorAll('.page').forEach(p => p.classList.toggle('active', p.id === 'page-' + id));
  window.scrollTo({{ top: 0, behavior: 'instant' }});
}}
</script>
</body>
</html>
"""
    OUT_HTML.parent.mkdir(parents=True, exist_ok=True)
    OUT_HTML.write_text(doc, encoding="utf-8")
    print(f"[wiki] built {OUT_HTML} ({OUT_HTML.stat().st_size:,} bytes)")


if __name__ == "__main__":
    build()
