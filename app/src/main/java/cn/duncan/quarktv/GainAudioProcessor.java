package cn.duncan.quarktv;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;

/**
 * PCM 16-bit 软件增益：把 ExoPlayer 输出音量从系统上限 100% 扩到 150%。
 *
 * ExoPlayer.setVolume() 会被钳制在 0~1，AudioTrack 也会把 >1 的 gain 夹回 1，
 * 所以要真正放大只能在送入 AudioTrack 前对 PCM 采样做乘法。
 * 播放器音量固定为 1.0（unity gain），全部音量控制由这里承担，
 * 增益随时可变且立即生效（isActive 恒定，gain==1 时原样拷贝）。
 */
public class GainAudioProcessor extends BaseAudioProcessor {

    private volatile float gain = 1.0f;

    public void setGain(float g) { gain = g < 0f ? 0f : g; }

    public float getGain() { return gain; }

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat input)
            throws AudioProcessor.UnhandledAudioFormatException {
        // 只处理 16-bit PCM；其它编码（如直通 AC3）交给系统，不做放大
        if (input.encoding != C.ENCODING_PCM_16BIT) {
            throw new AudioProcessor.UnhandledAudioFormatException(input);
        }
        return input;
    }

    @Override
    public boolean isActive() {
        return inputAudioFormat != null && inputAudioFormat != AudioProcessor.AudioFormat.NOT_SET;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int size = inputBuffer.remaining();
        if (size == 0) return;
        float g = gain;
        ByteBuffer out = replaceOutputBuffer(size);
        out.order(inputBuffer.order());
        ShortBuffer in = inputBuffer.asShortBuffer();
        ShortBuffer dst = out.asShortBuffer();
        while (in.hasRemaining()) {
            int v = (int) (in.get() * g);
            // 150% 放大会削波，这里做硬限幅避免溢出变成爆音
            if (v > Short.MAX_VALUE) v = Short.MAX_VALUE;
            else if (v < Short.MIN_VALUE) v = Short.MIN_VALUE;
            dst.put((short) v);
        }
        inputBuffer.position(inputBuffer.position() + in.position() * 2);
        out.position(dst.position() * 2);
        out.flip(); // BaseAudioProcessor.getOutput() 直接返回 buffer，需要自己 flip
    }
}
