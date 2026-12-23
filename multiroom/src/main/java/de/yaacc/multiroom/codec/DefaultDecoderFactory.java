/*
 *
 * Copyright (C) 2026 Tobias Schoene www.yaacc.de
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package de.yaacc.multiroom.codec;

import de.yaacc.multiroom.engine.DecoderException;



/**
 * pcm is decoded here; flac, opus and ogg go to the platform factory given. FLAC has a decoder of its own ({@link SoftwareFlacDecoder}): it is used where
 * the platform has none (no factory at all, or the platform says {@link DecoderException.Reason#UNAVAILABLE}), so a player can offer FLAC on every
 * device, and always if the factory is told so ({@code softwareFlacFirst}, for a device whose platform decoder is not trusted). Any other failure of the
 * platform (a header it refuses) is not hidden by the fallback.
 */
public final class DefaultDecoderFactory implements DecoderFactory {

    private final DecoderFactory platform;
    private final boolean softwareFlacFirst;

    /** @param platform makes the decoders of the compressed codecs; null when the platform has none */
    public DefaultDecoderFactory(DecoderFactory platform) {
        this(platform, false);
    }

    /**
     * @param platform          makes the decoders of the compressed codecs; null when the platform has none
     * @param softwareFlacFirst true: FLAC is always decoded in software, even where the platform has a decoder
     */
    public DefaultDecoderFactory(DecoderFactory platform, boolean softwareFlacFirst) {
        this.platform = platform;
        this.softwareFlacFirst = softwareFlacFirst;
    }

    @Override
    public FrameDecoder create(CodecHeader header, int maxFramesPerChunk) throws DecoderException {
        if (header.getCodec() == Codec.PCM) {
            return new PcmFrameDecoder(header.getWaveFormat(), maxFramesPerChunk);
        }
        if (header.getCodec() == Codec.FLAC) {
            if (platform == null || softwareFlacFirst) {
                return SoftwareFlacDecoder.create(header, maxFramesPerChunk);
            }
            try {
                return platform.create(header, maxFramesPerChunk);
            } catch (DecoderException e) {
                if (e.getReason() == DecoderException.Reason.UNAVAILABLE) {
                    return SoftwareFlacDecoder.create(header, maxFramesPerChunk);
                }
                throw e;
            }
        }
        if (platform != null) {
            return platform.create(header, maxFramesPerChunk);
        }
        throw new DecoderException(DecoderException.Reason.UNAVAILABLE, "no decoder for this codec");
    }
}
