"""Strict offline glTF 2 accessors. Bytes never leave the source directory."""
import base64
import json
import struct
from pathlib import Path
from urllib.parse import unquote, unquote_to_bytes, urlsplit

import numpy as np

_COMPONENTS = {5120: 'i1', 5121: 'u1', 5122: '<i2', 5123: '<u2', 5125: '<u4', 5126: '<f4'}
_DIMS = {'SCALAR': (1, 1), 'VEC2': (1, 2), 'VEC3': (1, 3), 'VEC4': (1, 4),
         'MAT2': (2, 2), 'MAT3': (3, 3), 'MAT4': (4, 4)}
LIMIT = 256 * 1024 ** 2


def check(condition, message):
    if not condition:
        raise ValueError(message)


def integer(value, label='integer', minimum=0, maximum=2**32 - 1):
    check(type(value) is int and minimum <= value <= maximum, f'Invalid {label}: {value}')
    return value


def item(array, index, label):
    return array[integer(index, label, maximum=len(array) - 1)]


def _glb(raw):
    check(len(raw) >= 20 and struct.unpack_from('<4sII', raw) == (b'glTF', 2, len(raw)),
          'Invalid GLB header, version or length')
    offset, chunks, binary = 12, 0, None
    while offset < len(raw):
        check(offset + 8 <= len(raw), 'Truncated GLB chunk header')
        size, kind = struct.unpack_from('<I4s', raw, offset)
        offset += 8
        check(size % 4 == 0 and offset + size <= len(raw), 'Invalid GLB chunk length')
        data = memoryview(raw)[offset:offset + size]
        if chunks == 0:
            check(kind == b'JSON', 'GLB must start with JSON')
            payload = bytes(data)
        elif kind == b'BIN\0':
            check(chunks == 1, 'BIN must be second')
            binary = data
        else:
            check(kind != b'JSON', 'Duplicate GLB JSON')
        offset += size
        chunks += 1
    return payload, binary


class Document:
    """A bounded per-import cache. Matrix accessor components retain column-major order."""

    def __init__(self, path):
        path = Path(path).resolve(strict=True)
        check(path.is_file() and path.stat().st_size <= LIMIT, 'Source exceeds 256 MiB')
        self.folder = path.parent
        self.bytes_left = LIMIT
        raw = path.read_bytes()
        payload, binary = _glb(raw) if raw.startswith(b'glTF') else (raw, None)
        self.root = json.loads(payload.decode('utf-8-sig'), parse_constant=self._invalid_number)
        check(self.root['asset']['version'] == '2.0' and
              self.root['asset'].get('minVersion', '2.0') == '2.0', 'Expected glTF 2.0')
        self.buffers, self.cache = [], {}
        self.basis = {}
        for i, buf in enumerate(self.root.get('buffers', [])):
            size = integer(buf['byteLength'], 'buffer length', 1, self.bytes_left)
            if 'uri' in buf:
                data = self.uri(buf['uri'])
                check(len(data) >= size, f'buffers[{i}] truncated')
            elif (i > 0 or binary is None) and any(
                    key in self.root.get('extensionsRequired', []) and
                    buf.get('extensions', {}).get(key, {}).get('fallback') is True
                    for key in ('EXT_meshopt_compression', 'KHR_meshopt_compression')):
                # A fallback placeholder has no bytes. Only the matching decoder can fill its views.
                data = b''
            else:
                check(i == 0 and binary is not None and size <= len(binary) <= size + 3,
                      f'buffers[{i}] missing or invalid GLB payload')
                data = binary
                self.bytes_left -= len(binary)
            self.buffers.append(memoryview(data)[:size])

    @staticmethod
    def _invalid_number(value):
        raise ValueError(f'Invalid JSON number {value}')

    def uri(self, uri):
        if uri.startswith('data:'):
            header, sep, payload = uri.partition(',')
            check(sep and len(payload) <= self.bytes_left * 4 + 8, 'Invalid or oversized data URI')
            data = unquote_to_bytes(payload)
            if header.endswith(';base64'):
                data = base64.b64decode(data, validate=True)
        else:
            ref = urlsplit(uri)
            name = unquote(ref.path, errors='strict')
            check(not (ref.scheme or ref.netloc or ref.query or ref.fragment) and
                  not name.startswith('/') and '\\' not in name and ':' not in name,
                  'Only relative local paths are accepted')
            path = (self.folder / name).resolve(strict=True)
            check(path.is_relative_to(self.folder) and path.is_file() and
                  path.stat().st_size <= self.bytes_left, 'External file outside source directory or too large')
            data = path.read_bytes()
        check(len(data) <= self.bytes_left, 'Input resource budget exceeded')
        self.bytes_left -= len(data)
        return data

    def view(self, index):
        spec = item(self.root['bufferViews'], index, 'bufferView')
        source = item(self.buffers, spec['buffer'], 'buffer')
        first = integer(spec.get('byteOffset', 0))
        end = first + integer(spec['byteLength'], 'view size', 1)
        check(end <= len(source), f'bufferViews[{index}] exceeds buffer')
        return source[first:end], spec

    def _read(self, part, count, dtype, cols, rows, sparse=False):
        data, spec = self.view(part['bufferView'])
        offset = integer(part.get('byteOffset', 0))
        width = rows * dtype.itemsize
        step = (width + 3) & ~3 if cols > 1 else width
        stride = cols * step
        if 'byteStride' in spec:
            n = integer(spec['byteStride'], 'byteStride', 4, 252)
            check(not sparse and n >= stride and n % 4 == 0, 'Invalid interleaved or sparse stride')
            stride = n
        check(offset % dtype.itemsize == 0 and
              (spec.get('byteOffset', 0) + offset) % dtype.itemsize == 0,
              'Misaligned accessor')
        check(offset + (count - 1) * stride + (cols - 1) * step + width <= len(data),
              'Accessor exceeds bufferView')
        return np.ndarray((count, cols, rows), dtype, data, offset,
                          (stride, step, dtype.itemsize)).reshape(count, -1)

    def accessor(self, index, kind=None, components=None, normalized=None):
        spec = item(self.root['accessors'], index, 'accessor')
        code = spec['componentType']
        norm = spec.get('normalized', False)
        check(spec['type'] in _DIMS and code in _COMPONENTS and type(norm) is bool and
              (not norm or code in (5120, 5121, 5122, 5123)) and
              (kind is None or spec['type'] == kind) and
              (components is None or code in components) and
              (normalized is None or norm == normalized), f'accessors[{index}] wrong format for attribute')
        if index not in self.cache:
            count = integer(spec['count'], 'accessor count', 1, 4_000_000)
            cols, rows = _DIMS[spec['type']]
            dtype = np.dtype(_COMPONENTS[code])
            self.bytes_left -= count * cols * rows * (4 if norm else dtype.itemsize)
            check(self.bytes_left >= 0, 'Decoded accessor budget exceeded')
            if 'bufferView' in spec:
                values = self._read(spec, count, dtype, cols, rows)
            else:
                check('byteOffset' not in spec, 'Accessor offset requires bufferView')
                values = np.zeros((count, cols * rows), dtype=dtype)
            if 'sparse' in spec:
                sparse = spec['sparse']
                n = integer(sparse['count'], 'sparse count', 1, count)
                indices = sparse['indices']
                ind_type = indices['componentType']
                check(ind_type in (5121, 5123, 5125), 'Non-unsigned sparse indices')
                ids = self._read(indices, n, np.dtype(_COMPONENTS[ind_type]), 1, 1, True)[:, 0]
                check(ids[-1] < count and np.all(ids[1:] > ids[:-1]), 'Out-of-order or invalid sparse indices')
                values = values.copy()
                values[ids] = self._read(sparse['values'], n, dtype, cols, rows, True)
            if norm:
                values = np.maximum(values.astype(np.float32) / np.iinfo(dtype).max, -1)
            check(np.isfinite(values).all(), f'Non-finite values in accessors[{index}]')
            values.flags.writeable = False
            self.cache[index] = values
        return self.cache[index]
