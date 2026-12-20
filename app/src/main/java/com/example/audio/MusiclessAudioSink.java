package com.example.audio;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioOffloadSupport;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import java.nio.ByteBuffer;

/** Runs the asynchronous Spleeter ONNX processor outside DefaultAudioSink's synchronous buffer loop. */
@UnstableApi
public final class MusiclessAudioSink extends ForwardingAudioSink {
    private final MusiclessAudioProcessor processor;
    private Format inputFormat, pendingFormat;
    private AudioSinkConfig inputConfig, pendingConfig;
    private ByteBuffer window = AudioProcessor.EMPTY_BUFFER, output = AudioProcessor.EMPTY_BUFFER;
    static final int SLICE_BYTES = MusiclessDsp.RATE / 50 * 4;
    private long startUs = C.TIME_UNSET, outputFrames, outputTimeUs;
    private boolean draining, discontinuity;
    private long inputFrames;
    private ByteBuffer inputBuffer;
    private InitializationException deferredInit;
    private WriteException deferredWrite;
    private final MusiclessLead lead = new MusiclessLead();
    private int rebuffers;
    private float speed = 1f;
    private long holdStart;
    private String holdReason = "start";

    public MusiclessAudioSink(AudioSink sink, MusiclessAudioProcessor processor) {
        super(sink);
        this.processor = processor;
    }

    private void updateHold() {
        if (processor.passThrough || startUs == C.TIME_UNSET) {
            return;
        }
        long positionUs = super.getCurrentPositionUs(false);
        long playedUs = positionUs == CURRENT_POSITION_NOT_SET ? 0 : Math.max(0, positionUs - startUs);
        long availableUs = (outputFrames + processor.readyFrames()) * 1_000_000 / MusiclessDsp.RATE;
        boolean canStart = outputFrames * 4 > unwrittenBytes();
        if (!lead.update(availableUs - playedUs, canStart, processor.isEnded(), speed)) {
            return;
        }
        if (lead.holding) {
            holdStart = System.nanoTime();
            processor.beginHold();
        } else {
            logHold();
            if ("underrun".equals(holdReason) && ++rebuffers == 2) {
                MusiclessHold.publishSlow(this);
            }
            holdReason = "underrun";
        }
        MusiclessHold.publish(this, lead.holding);
    }

    private void logHold() {
        long end = System.nanoTime();
        long inputEnd = processor.inputReadyNs == 0 ? end : processor.inputReadyNs;
        android.util.Log.i("Musicless", "hold reason=" + holdReason
                + " waitInputMs=" + Math.max(0, (inputEnd - holdStart) / 1000000)
                + " queueMs=" + processor.queueMs
                + " waitModelMs=" + processor.waitModelMs
                + " inferMs=" + processor.inferMs
                + " totalMs=" + (end - holdStart) / 1000000);
    }

    private void clearHold() {
        if (lead.holding) {
            logHold();
        }
        lead.reset();
        MusiclessHold.publish(this, false);
    }

    @Override
    public boolean supportsFormat(Format format) {
        return getFormatSupport(format) != SINK_FORMAT_UNSUPPORTED;
    }

    @Override
    public int getFormatSupport(Format format) {
        return MimeTypes.AUDIO_RAW.equals(format.sampleMimeType)
                && format.pcmEncoding == C.ENCODING_PCM_16BIT
                && (format.channelCount == Format.NO_VALUE
                        || (format.channelCount >= 1 && format.channelCount <= 2))
                ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED;
    }

    @Override
    public AudioOffloadSupport getFormatOffloadSupport(Format format) {
        return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }

    @Override
    public void setOffloadMode(int mode) {
        super.setOffloadMode(OFFLOAD_MODE_DISABLED);
    }

    @Override
    public void setPlaybackParameters(PlaybackParameters parameters) {
        super.setPlaybackParameters(parameters);
        speed = parameters.speed;
    }

    @Override
    public void configure(AudioSinkConfig config) throws ConfigurationException {
        Format format = config.format;
        if (!supportsFormat(format) || format.channelCount == Format.NO_VALUE) {
            throw new ConfigurationException("Musicless requires PCM16 mono/stereo", format);
        }
        pendingConfig = config;
        pendingFormat = format;
        if (inputFormat == null) {
            applyFormat();
        }
    }

    private void applyFormat() throws ConfigurationException {
        Format format = pendingFormat;
        clearHold();
        holdReason = "start";
        rebuffers = 0;
        boolean separateOnDevice = MusiclessSource.isSeparateOnDevice(pendingConfig);
        boolean nextPassThrough = !separateOnDevice;
        if (processor.passThrough != nextPassThrough) {
            processor.reset();
        }
        processor.passThrough = nextPassThrough;
        try {
            processor.configure(new AudioProcessor.AudioFormat(
                    format.sampleRate, format.channelCount, format.pcmEncoding));
        } catch (AudioProcessor.UnhandledAudioFormatException error) {
            throw new ConfigurationException(error, format);
        }
        processor.flush();
        configureOutput(format);
        inputFormat = format;
        pendingFormat = null;
        startUs = C.TIME_UNSET;
        outputFrames = inputFrames = 0;
        draining = discontinuity = false;
        inputBuffer = null;
    }

    private void configureOutput(Format format) throws ConfigurationException {
        Format resampled = processor.passThrough
                ? format
                : format.buildUpon()
                        .setSampleRate(MusiclessDsp.RATE)
                        .setChannelCount(2)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoderDelay((int) ((long) format.encoderDelay * MusiclessDsp.RATE / format.sampleRate))
                        .setEncoderPadding((int) ((long) format.encoderPadding * MusiclessDsp.RATE / format.sampleRate))
                        .build();
        super.configure(new AudioSinkConfig.Builder(resampled)
                .setPreferredBufferSizeOverride(pendingConfig.preferredBufferSizeOverride)
                .setTimeline(pendingConfig.timeline)
                .setMediaPeriodId(pendingConfig.mediaPeriodId)
                .build());
        inputConfig = pendingConfig;
    }

    @Override
    public boolean handleBuffer(ByteBuffer buffer, long timeUs, int count)
            throws InitializationException, WriteException {
        rethrowDeferred();
        if (pendingFormat != null) {
            if (pendingFormat.sampleRate == inputFormat.sampleRate
                    && pendingFormat.channelCount == inputFormat.channelCount
                    && pendingFormat.encoderDelay == inputFormat.encoderDelay
                    && pendingFormat.encoderPadding == inputFormat.encoderPadding
                    && java.util.Objects.equals(pendingConfig.mediaPeriodId, inputConfig.mediaPeriodId)) {
                try {
                    configureOutput(pendingFormat);
                } catch (ConfigurationException error) {
                    throw new IllegalStateException(error);
                }
                pendingFormat = null;
            } else {
                processor.queueEndOfStream();
                if (!drain() || !processor.isEnded()) {
                    updateHold();
                    return false;
                }
                try {
                    applyFormat();
                } catch (ConfigurationException error) {
                    throw new IllegalStateException(error);
                }
            }
        }
        if (inputBuffer == null) {
            long expectedUs = startUs + inputFrames * 1000000L / inputFormat.sampleRate;
            if (startUs != C.TIME_UNSET && (discontinuity || Math.abs(timeUs - expectedUs) > 200000)) {
                processor.queueEndOfStream();
                if (!drain() || !processor.isEnded()) {
                    updateHold();
                    return false;
                }
                clearHold();
                holdReason = "seek";
                processor.flush();
                startUs = C.TIME_UNSET;
                outputFrames = inputFrames = 0;
                super.handleDiscontinuity();
            }
            discontinuity = false;
            inputBuffer = buffer;
        }
        if (startUs == C.TIME_UNSET) {
            startUs = timeUs;
            updateHold();
        }
        if (!drain() && processor.passThrough) {
            return false;
        }
        int before = buffer.remaining();
        processor.queueInput(buffer);
        inputFrames += (before - buffer.remaining()) / (inputFormat.channelCount * 2);
        drain();
        updateHold();
        if (buffer.hasRemaining()) {
            return false;
        }
        inputBuffer = null;
        return true;
    }

    private boolean drain() throws InitializationException, WriteException {
        while (true) {
            processor.checkFailure();
            if (!output.hasRemaining()) {
                if (!window.hasRemaining()) {
                    window = processor.getOutput();
                    if (!window.hasRemaining()) {
                        return true;
                    }
                    outputFrames += window.remaining() / outputFrameBytes();
                }
                outputTimeUs = startUs + (outputFrames - window.remaining() / outputFrameBytes())
                        * 1000000L / (processor.passThrough ? inputFormat.sampleRate : MusiclessDsp.RATE);
                output = window.duplicate().order(window.order());
                output.limit(output.position() + Math.min(window.remaining(), SLICE_BYTES));
                window.position(output.limit());
            }
            if (!super.handleBuffer(output, outputTimeUs, 1)) {
                return false;
            }
        }
    }

    private int outputFrameBytes() {
        return processor.passThrough ? inputFormat.channelCount * 2 : 4;
    }

    private int unwrittenBytes() {
        return output.remaining() + window.remaining();
    }

    @Override
    public void playToEndOfStream() throws WriteException {
        if (!draining) {
            processor.queueEndOfStream();
            draining = true;
        }
        try {
            rethrowDeferred();
            if (drain() && processor.isEnded()) {
                super.playToEndOfStream();
            }
            updateHold();
        } catch (InitializationException error) {
            WriteException failure = new WriteException(-1, inputFormat, false);
            failure.initCause(error);
            throw failure;
        }
    }

    @Override
    public void handleDiscontinuity() {
        discontinuity = true;
    }

    private void rethrowDeferred() throws InitializationException, WriteException {
        InitializationException init = deferredInit;
        WriteException write = deferredWrite;
        deferredInit = null;
        deferredWrite = null;
        if (init != null) {
            throw init;
        }
        if (write != null) {
            throw write;
        }
    }

    @Override
    public boolean hasPendingData() {
        if (startUs != C.TIME_UNSET && deferredInit == null && deferredWrite == null) {
            try {
                drain();
            } catch (InitializationException error) {
                deferredInit = error;
            } catch (WriteException error) {
                deferredWrite = error;
            }
        }
        updateHold();
        return unwrittenBytes() > 0 || processor.hasPendingData() || super.hasPendingData();
    }

    @Override
    public boolean isEnded() {
        return draining && unwrittenBytes() == 0 && processor.isEnded() && super.isEnded();
    }

    @Override
    public void flush() {
        clearHold();
        holdReason = startUs == C.TIME_UNSET ? "start" : "seek";
        super.flush();
        processor.flush();
        window = output = AudioProcessor.EMPTY_BUFFER;
        startUs = C.TIME_UNSET;
        outputFrames = inputFrames = 0;
        draining = discontinuity = false;
        inputBuffer = null;
        deferredInit = null;
        deferredWrite = null;
    }

    @Override
    public void reset() {
        clearHold();
        holdReason = "start";
        super.reset();
        processor.reset();
        inputFormat = pendingFormat = null;
        inputConfig = pendingConfig = null;
        window = output = AudioProcessor.EMPTY_BUFFER;
        startUs = C.TIME_UNSET;
        outputFrames = inputFrames = 0;
        draining = discontinuity = false;
        inputBuffer = null;
        deferredInit = null;
        deferredWrite = null;
    }

    @Override
    public void release() {
        reset();
        super.release();
    }
}
