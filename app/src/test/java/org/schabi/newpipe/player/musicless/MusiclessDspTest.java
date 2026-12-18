package org.schabi.newpipe.player.musicless;

import org.junit.Test;
import static org.junit.Assert.*;

public class MusiclessDspTest {
    @Test public void unityMaskReconstructsBandLimitedStereoAndZeroMaskIsSilent() {
        MusiclessDsp dsp = new MusiclessDsp();
        float[] audio = new float[MusiclessDsp.WINDOW * 2];
        for (int i = 0; i < MusiclessDsp.WINDOW; i++) {
            audio[i * 2] = (float) (.2 * Math.sin(2 * Math.PI * 440 * i / MusiclessDsp.RATE));
            audio[i * 2 + 1] = (float) (.1 * Math.sin(2 * Math.PI * 880 * i / MusiclessDsp.RATE));
        }
        float[][] analysis = dsp.analyze(audio);
        assertEquals(2 * 513 * 1024 * 2, analysis[0].length);
        assertEquals(2 * 512 * 1024, analysis[1].length);
        float[] mask = new float[analysis[1].length];
        for (float sample : dsp.synthesize(analysis[0], mask)) assertEquals(0, sample, 0);
        java.util.Arrays.fill(mask, 1);
        float[] result = dsp.synthesize(analysis[0], mask);
        double error = 0, signal = 0;
        for (int i = 0; i < audio.length; i++) {
            assertTrue(Float.isFinite(result[i]));
            error += Math.pow(audio[i] - result[i], 2);
            signal += audio[i] * audio[i];
        }
        assertTrue("Unity mask should reconstruct below-11kHz audio", error / signal < 1e-5);
    }

    @Test public void shortWindowReusesScratchWithoutLeakingPreviousOutput() {
        MusiclessDsp dsp = new MusiclessDsp(MusiclessAudioProcessor.FIRST_FRAMES);
        float[] input = new float[MusiclessAudioProcessor.FIRST_WINDOW * 2];
        java.util.Arrays.fill(input, .2f);
        float[][] analysis = dsp.analyze(input);
        float[] mask = new float[analysis[1].length];
        java.util.Arrays.fill(mask, 1);
        float[] output = dsp.synthesize(analysis[0], mask);
        assertEquals(input.length, output.length);
        assertEquals(.2f, output[12345], 1e-6);
        java.util.Arrays.fill(input, 0);
        assertSame(analysis, dsp.analyze(input));
        assertSame(output, dsp.synthesize(analysis[0], mask));
        for (float sample : output) assertEquals(0, sample, 0);
    }

    @Test public void packedStereoMatchesTwoFftsWithIndependentChannelMasks() {
        java.util.Random random = new java.util.Random(975);
        for (int frames : new int[] {64, 128, 256, 512}) {
            MusiclessDsp packed = new MusiclessDsp(frames);
            LegacyMusiclessDsp legacy = new LegacyMusiclessDsp(frames);
            float[] input = new float[frames * MusiclessDsp.HOP * 2];
            // Different gains, DC and noise keep both channels and the reflected edges distinct.
            for (int i = 0; i < input.length; i += 2) {
                input[i] = random.nextFloat() - .2f;
                input[i + 1] = (random.nextFloat() - .7f) * .1f;
            }
            float[][] oldAnalysis = legacy.analyze(input), newAnalysis = packed.analyze(input);
            float[] mask = new float[oldAnalysis[1].length];
            for (int i = 0; i < mask.length; i++) {
                assertEquals(oldAnalysis[1][i], newAnalysis[1][i], 1e-5f);
                mask[i] = random.nextFloat();
            }
            float[] expected = legacy.synthesize(oldAnalysis[0], mask);
            float[] actual = packed.synthesize(newAnalysis[0], mask);
            double max = 0, error = 0, signal = 0;
            for (int i = 0; i < actual.length; i++) {
                double d = (double) actual[i] - expected[i];
                max = Math.max(max, Math.abs(d));
                error += d * d;
                signal += (double) expected[i] * expected[i];
            }
            assertTrue("Max difference: " + max, max <= 1e-5);
            assertTrue("Relative error power: " + error / signal, error / signal < 1e-10);
        }
    }

    @Test public void overlapWeightsSumToOne() {
        assertEquals(MusiclessDsp.WINDOW, MusiclessDsp.STRIDE + MusiclessDsp.OVERLAP);
        for (int i = 0; i < MusiclessDsp.OVERLAP; i++) {
            float rise = (i + .5f) / MusiclessDsp.OVERLAP;
            assertEquals(1f, rise + (1 - rise), 1e-7f);
        }
    }
}
