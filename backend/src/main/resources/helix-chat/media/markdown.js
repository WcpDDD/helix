(function (root) {
  function escapeHtml(value) {
    return String(value)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function safeHref(href) {
    const value = String(href || '').trim().replace(/&amp;/g, '&');
    if (/^https?:\/\//i.test(value) || /^mailto:/i.test(value)) {
      return value;
    }
    if (/^[a-z][a-z0-9+.-]*:/i.test(value) || value.startsWith('//') || value.startsWith('\\\\')) {
      return '';
    }
    return value;
  }

  function link(label, href) {
    const target = safeHref(href);
    if (!target) {
      return label;
    }
    if (/^https?:\/\//i.test(target) || /^mailto:/i.test(target)) {
      return '<a href="' + escapeHtml(target) + '" target="_blank" rel="noopener noreferrer">' + label + '</a>';
    }
    return '<a href="#" data-path="' + escapeHtml(target) + '">' + label + '</a>';
  }

  function inline(raw) {
    const codes = [];
    let text = String(raw).replace(/`([^`\n]+)`/g, (_, code) => {
      codes.push(code);
      return '\u0000CODE' + (codes.length - 1) + '\u0000';
    });
    text = escapeHtml(text);
    text = text.replace(/!\[([^\]]*)\]\(([^)\s]+)\)/g, (_, alt, src) => {
      const target = safeHref(src);
      if (!/^https?:\/\//i.test(target)) {
        return alt;
      }
      return '<img alt="' + alt + '" src="' + escapeHtml(target) + '">';
    });
    text = text.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_, label, href) => link(label, href));
    text = text.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    text = text.replace(/__([^_]+)__/g, '<strong>$1</strong>');
    text = text.replace(/~~([^~]+)~~/g, '<del>$1</del>');
    text = text.replace(/(^|[^*\w])\*([^*\n]+)\*(?!\*)/g, '$1<em>$2</em>');
    text = text.replace(/\u0000CODE(\d+)\u0000/g, (_, index) => '<code>' + escapeHtml(codes[Number(index)]) + '</code>');
    return text;
  }

  function fenceHtml(lang, code) {
    const name = String(lang || '').trim();
    return '<pre><code' + (name ? ' data-lang="' + escapeHtml(name) + '"' : '') + '>'
      + escapeHtml(String(code).replace(/\n$/, '')) + '</code></pre>';
  }

  function splitRow(line) {
    let text = line.trim();
    if (text.startsWith('|')) {
      text = text.slice(1);
    }
    if (text.endsWith('|')) {
      text = text.slice(0, -1);
    }
    return text.split('|').map((cell) => cell.trim());
  }

  function isTableSep(line) {
    return /^\s*\|?[\s:|-]+\|[\s:|-]*\|?\s*$/.test(line) && line.includes('-');
  }

  function listMark(line) {
    const match = /^(\s*)([-*+]|\d+[.)])\s+(.*)$/.exec(line);
    if (!match) {
      return null;
    }
    return {
      indent: match[1].replace(/\t/g, '  ').length,
      ordered: /^\d/.test(match[2]),
      text: match[3],
    };
  }

  function renderMarkdown(source) {
    const fences = [];
    let text = String(source || '').replace(/\r\n/g, '\n');
    text = text.replace(/```([^\n`]*)\n?([\s\S]*?)```/g, (_, lang, code) => {
      fences.push({ lang, code });
      return '\n\u0000FENCE' + (fences.length - 1) + '\u0000\n';
    });
    text = text.replace(/```([^\n`]*)\n?([\s\S]*)$/g, (_, lang, code) => {
      fences.push({ lang, code });
      return '\n\u0000FENCE' + (fences.length - 1) + '\u0000\n';
    });
    const lines = text.split('\n');
    const html = [];
    let index = 0;
    while (index < lines.length) {
      const line = lines[index];
      const fence = /^\u0000FENCE(\d+)\u0000$/.exec(line.trim());
      if (fence) {
        const block = fences[Number(fence[1])];
        html.push(fenceHtml(block.lang, block.code));
        index += 1;
        continue;
      }
      if (!line.trim()) {
        index += 1;
        continue;
      }
      const heading = /^(#{1,6})\s+(.*)$/.exec(line);
      if (heading) {
        const level = heading[1].length;
        html.push('<h' + level + '>' + inline(heading[2].replace(/\s+#+\s*$/, '')) + '</h' + level + '>');
        index += 1;
        continue;
      }
      if (/^\s{0,3}([-*_])(?:\s*\1){2,}\s*$/.test(line)) {
        html.push('<hr>');
        index += 1;
        continue;
      }
      if (/^\s*>/.test(line)) {
        const quoted = [];
        while (index < lines.length && /^\s*>/.test(lines[index])) {
          quoted.push(lines[index].replace(/^\s*>\s?/, ''));
          index += 1;
        }
        html.push('<blockquote>' + renderMarkdown(quoted.join('\n')) + '</blockquote>');
        continue;
      }
      if (line.includes('|') && index + 1 < lines.length && isTableSep(lines[index + 1])) {
        const header = splitRow(line);
        index += 2;
        const rows = [];
        while (index < lines.length && lines[index].includes('|') && lines[index].trim()) {
          rows.push(splitRow(lines[index]));
          index += 1;
        }
        let table = '<table><thead><tr>' + header.map((cell) => '<th>' + inline(cell) + '</th>').join('') + '</tr></thead><tbody>';
        for (const row of rows) {
          table += '<tr>' + header.map((_, cell) => '<td>' + inline(row[cell] || '') + '</td>').join('') + '</tr>';
        }
        html.push(table + '</tbody></table>');
        continue;
      }
      const mark = listMark(line);
      if (mark) {
        html.push(readList(lines, index, mark.indent).html);
        index = readList(lines, index, mark.indent).next;
        continue;
      }
      const paragraph = [line.replace(/ {2}$/, line.endsWith('  ') ? '\n' : '')];
      const breaks = [line.endsWith('  ') || line.endsWith('\\')];
      index += 1;
      while (index < lines.length) {
        const next = lines[index];
        if (!next.trim() || listMark(next) || /^(#{1,6})\s+/.test(next) || /^\s*>/.test(next)
            || /^\u0000FENCE\d+\u0000$/.test(next.trim()) || /^\s{0,3}([-*_])(?:\s*\1){2,}\s*$/.test(next)
            || (next.includes('|') && index + 1 < lines.length && isTableSep(lines[index + 1]))) {
          break;
        }
        paragraph.push(next.replace(/\\$/, '').replace(/ {2}$/, ''));
        breaks.push(next.endsWith('  ') || next.endsWith('\\'));
        index += 1;
      }
      let body = '';
      for (let part = 0; part < paragraph.length; part += 1) {
        if (part > 0) {
          body += breaks[part - 1] ? '<br>' : ' ';
        }
        body += inline(paragraph[part].replace(/\\$/, '').trim());
      }
      html.push('<p>' + body + '</p>');
    }
    return html.join('');
  }

  function readList(lines, start, indent) {
    const first = listMark(lines[start]);
    const ordered = first.ordered;
    const items = [];
    let index = start;
    while (index < lines.length) {
      const mark = listMark(lines[index]);
      if (!mark || mark.indent < indent || (mark.indent === indent && mark.ordered !== ordered)) {
        break;
      }
      if (mark.indent > indent) {
        break;
      }
      const parts = [mark.text];
      index += 1;
      let nested = '';
      while (index < lines.length) {
        const nextMark = listMark(lines[index]);
        if (nextMark && nextMark.indent > indent) {
          const child = readList(lines, index, nextMark.indent);
          nested += child.html;
          index = child.next;
          continue;
        }
        if (nextMark) {
          break;
        }
        if (!lines[index].trim()) {
          const following = lines[index + 1];
          const followMark = following ? listMark(following) : null;
          if (followMark && followMark.indent >= indent) {
            index += 1;
            continue;
          }
          break;
        }
        if (/^\s{2,}\S/.test(lines[index]) || !/^(#{1,6})\s+/.test(lines[index])) {
          if (/^(#{1,6})\s+/.test(lines[index]) || /^\s*>/.test(lines[index])
              || /^\u0000FENCE\d+\u0000$/.test(lines[index].trim())) {
            break;
          }
          parts.push(lines[index].trim());
          index += 1;
          continue;
        }
        break;
      }
      items.push('<li>' + inline(parts.join(' ')) + nested + '</li>');
    }
    return {
      html: (ordered ? '<ol>' : '<ul>') + items.join('') + (ordered ? '</ol>' : '</ul>'),
      next: index,
    };
  }

  root.renderMarkdown = renderMarkdown;
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = { renderMarkdown };
  }
})(typeof globalThis !== 'undefined' ? globalThis : this);
