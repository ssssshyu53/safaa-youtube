#!/usr/bin/env python3
"""Create the fork resource overlay without maintaining copies of upstream translations."""

from pathlib import Path
import re
import shutil
import sys
import xml.etree.ElementTree as ET


ET.register_namespace('tools', 'http://schemas.android.com/tools')
ET.register_namespace('xliff', 'urn:oasis:names:tc:xliff:document:1.2')
# Preserve upstream credit/site, the plugin ecosystem label, and the stored theme ID.
EXCEPTIONS = {
    'wizestream_fork_attribution', 'sawn_wizestream_credit', 'website_encouragement',
    'plugin_host_wizestream', 'theme_color_wizestream_value', 'sawn_changelog_asset',
}
TOKENS = re.compile(r'https?://[^\s]+|[@?][\w.:/-]+|WizeStream|وايز[\s\u200c-]*ستريم|\bSawn\b|ص[َ]?و[ْ]?ن', re.I)
STRING_TYPES = {'string', 'plurals', 'string-array'}


def rebrand(resource, arabic):
    if (resource.tag not in STRING_TYPES
            or resource.get('name') in EXCEPTIONS
            or resource.get('translatable') == 'false'):
        return False

    def replace(text):
        if text is None:
            return None
        if arabic:
            # Let RTL branding determine the direction of formerly LTR brand runs.
            text = re.sub(r'\u2066(?=WizeStream)', '\u2068', text, flags=re.I)
        return TOKENS.sub(lambda m: m[0] if m[0].startswith(('http', '@', '?'))
                          else 'صفاء' if arabic else 'Safaa', text)

    changed = False
    for node in resource.iter():
        for field in ('text', 'tail') if node is not resource else ('text',):
            value = getattr(node, field)
            replacement = replace(value)
            if replacement != value:
                setattr(node, field, replacement)
                changed = True
    return changed


def is_arabic(qualifier):
    return re.match(r'values-(?:ar(?:-|$)|b\+ar(?:\+|$))', qualifier) is not None


def generate(main, fork, output, build_type):
    if output.exists():
        shutil.rmtree(output)
    shutil.copytree(fork, output)
    overrides = set()
    for path in sorted(fork.glob('values*/*.xml')):
        root = ET.parse(path)
        arabic = is_arabic(path.parent.name)
        changed = False
        for resource in root.getroot():
            overrides.add((path.parent.name, resource.tag, resource.get('name')))
            changed |= rebrand(resource, arabic)
        if changed:
            root.write(output / path.relative_to(fork), encoding='utf-8', xml_declaration=True)

    for path in sorted(main.glob('values*/*.xml')):
        qualifier = path.parent.name
        arabic = is_arabic(qualifier)
        root = ET.parse(path).getroot()
        branded = ET.Element('resources', root.attrib)
        for resource in root:
            if (qualifier, resource.tag, resource.get('name')) not in overrides and rebrand(resource, arabic):
                branded.append(resource)
        if len(branded):
            dest = output / qualifier / f'sawn_from_main_{path.name}'
            dest.parent.mkdir(parents=True, exist_ok=True)
            ET.ElementTree(branded).write(dest, encoding='utf-8', xml_declaration=True)

    suffix = {'debug': ' (تصحيح)', 'nightly': ' الليلي'}.get(build_type, '')
    (output / 'values-ar').mkdir(exist_ok=True)
    (output / 'values-ar/sawn_label.xml').write_text(
        f'<resources><string name="app_name">صفاء{suffix}</string></resources>\n', encoding='utf-8')


if __name__ == '__main__':
    generate(*map(Path, sys.argv[1:4]), sys.argv[4])
