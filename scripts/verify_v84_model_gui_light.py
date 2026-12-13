"""Reject model GUI lighting accidentally encoded as a texture reference."""
import json
import re

MODEL = re.compile(r'(?:^|/)assets/[^/]+/models/.+\.json$')
OSCILLATOR = re.compile(r'(?:^|/)assets/infinityexpansion2/models/(?:item/)?materials/oscillator_frame\.json$')


def unique_object(entries):
    value = {}
    for key, child in entries:
        if key in value:
            raise ValueError('Duplicate model key: ' + key)
        value[key] = child
    return value


def verify_model_gui_light(archive):
    """Inspect all model layers, including legacy copies not selected by current clients."""
    checked = 0
    for name in sorted(archive.namelist()):
        if not MODEL.search(name):
            continue
        raw = archive.read(name)
        oscillator = OSCILLATOR.search(name) is not None
        if not oscillator and b'gui_light' not in raw and b'\\u' not in raw:
            continue
        value = json.loads(raw, object_pairs_hook=unique_object)
        if not isinstance(value, dict):
            raise ValueError('Invalid GUI lighting model: ' + name)
        textures = value.get('textures', {})
        if isinstance(textures, dict) and 'gui_light' in textures:
            raise ValueError('gui_light is a texture target: ' + name)
        if oscillator and value.get('gui_light') != 'front':
            raise ValueError('Oscillator Frame requires top-level gui_light front: ' + name)
        if 'gui_light' in value and value['gui_light'] not in ('front', 'side'):
            raise ValueError('Invalid top-level gui_light: ' + name)
        checked += 1
    return checked
