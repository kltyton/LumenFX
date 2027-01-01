import {deflateRawSync} from 'node:zlib';
import {zip} from './zip.mjs';

export function archive(result,metadata) {
    return Buffer.from(zip(result,metadata,bytes=>deflateRawSync(bytes,{level:9})));
}
