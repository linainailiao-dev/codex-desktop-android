package com.ai.codex.nativechat.skydive;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;
import static org.webrtc.MediaStreamTrack.MediaType.*;
import static org.webrtc.RtpTransceiver.RtpTransceiverDirection.*;

/** Single-owner Android screen and voice transport. No camera, storage or screenshot loop. */
public final class SkydivePeer implements PeerConnection.Observer, DataChannel.Observer {
    public interface Sink {
        boolean permitsFrame();
        long frameEpoch();
        boolean needsReceipt(long epoch);
        void progress(String line);
        void interrupted(boolean offline);
        void incoming(String data);
        void sent(long frames, long bytes, long epoch, SkydiveOptions.Size source, SkydiveOptions.Size encoded);
        void failed(String reason);
    }

    private static boolean initialized;
    private static synchronized void initialize(Context app) {
        if (initialized) return;
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app)
                .setEnableInternalTracer(false).setFieldTrials("").createInitializationOptions());
        initialized = true;
    }

    private final Context app;
    private final Sink sink;
    private final SkydiveLink link;
    private final ScheduledExecutorService queue = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "screen-rtc"));
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile SkydiveOptions.Size format;
    private final boolean voice;
    private final AtomicBoolean recordFailed = new AtomicBoolean();
    private volatile boolean sending;
    private boolean mediaRunning; // RTC queue only
    private ScheduledFuture<?> reporter;
    private volatile long reportGeneration;
    private boolean offered, exchanged, started, opened;
    private volatile long captured = -1;
    private volatile long blackEpoch = -1;
    private long lastProbe, probeEpoch = -1;
    private final FrameCadence cadence = new FrameCadence();
    private long requestedStats, deliveredStats; // RTC queue
    public void interaction() { cadence.interaction(SystemClock.elapsedRealtime()); }
    public boolean blackFrame(long epoch) { return epoch > 0 && blackEpoch == epoch; }
    public long capturedEpoch() { return captured; }
    private EglBase egl;
    private PeerConnectionFactory factory;
    private PeerConnection peer;
    private SurfaceTextureHelper textures;
    private ScreenCapturerAndroid capture;
    private DataChannel events;
    private VideoSource videoSource;
    private VideoTrack video;
    private JavaAudioDeviceModule sound;
    private AudioSource audioSource;
    private AudioTrack audio;

    public SkydivePeer(Context app, SkydiveLink link, SkydiveOptions.Size format, boolean voice, Sink sink) {
        this.app = app.getApplicationContext();
        this.sink = sink;
        this.link = link;
        this.format = format;
        this.voice = voice;
    }

    private void submit(Runnable work) {
        if (closed.get()) return;
        try {
            queue.execute(() -> guarded(work));
        } catch (RejectedExecutionException done) { /* Session closed. */ }
    }

    private void guarded(Runnable work) {
        if (closed.get()) return;
        try { work.run(); }
        catch (RuntimeException | LinkageError error) { fail("WebRTC 处理失败，请检查设备的音视频支持。"); }
    }

    public void start(Intent permission) { submit(() -> prepare(permission)); }

    private void prepare(Intent permission) {
        initialize(app);
        egl = EglBase.create();
        var builder = JavaAudioDeviceModule.builder(app);
        if (voice) builder.setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback() {
            @Override public void onWebRtcAudioRecordInitError(String detail) { microphoneError(); }
            @Override public void onWebRtcAudioRecordStartError(
                    JavaAudioDeviceModule.AudioRecordStartErrorCode code, String detail) { microphoneError(); }
            @Override public void onWebRtcAudioRecordError(String detail) { microphoneError(); }
        });
        sound = builder.createAudioDeviceModule();
        // This selects whether initRecording creates an Android AudioRecord. The SDK reads
        // it during SDP negotiation, before session.created. Never toggle it to pause a call.
        sound.setAudioRecordEnabled(voice);
        sound.setMicrophoneMute(true);
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(sound)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        var rtc = new PeerConnection.RTCConfiguration(List.of());
        rtc.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        peer = factory.createPeerConnection(rtc, this);
        if (peer == null) { fail("设备无法建立 WebRTC 连接。"); return; }
        peer.setAudioRecording(false);
        peer.setAudioPlayout(false);
        RtpTransceiver audioLine;
        if (voice) {
            audioSource = factory.createAudioSource(new MediaConstraints());
            audio = factory.createAudioTrack("voice", audioSource);
            audio.setEnabled(false);
            audioLine = peer.addTransceiver(audio, new RtpTransceiver.RtpTransceiverInit(SEND_RECV));
        } else {
            audioLine = peer.addTransceiver(MEDIA_TYPE_AUDIO, new RtpTransceiver.RtpTransceiverInit(RECV_ONLY));
        }
        var audioCaps = voice ? factory.getRtpSenderCapabilities(MEDIA_TYPE_AUDIO) : factory.getRtpReceiverCapabilities(MEDIA_TYPE_AUDIO);
        if (!codec(audioLine, audioCaps, "audio/opus")) { fail("当前设备无法协商 Opus 音频。"); return; }

        videoSource = factory.createVideoSource(true);
        video = factory.createVideoTrack("display", videoSource);
        var videoLine = peer.addTransceiver(video, new RtpTransceiver.RtpTransceiverInit(SEND_ONLY));
        if (!codec(videoLine, factory.getRtpSenderCapabilities(MEDIA_TYPE_VIDEO), "video/H264")) {
            fail("此设备的 WebRTC 编码器未提供 H.264，不能共享屏幕。"); return;
        }
        var control = new DataChannel.Init();
        control.ordered = true;
        events = peer.createDataChannel("skydive_v1", control);
        if (events == null) { fail("无法创建动作通道。"); return; }
        events.registerObserver(this);
        textures = SurfaceTextureHelper.create("screen-texture", egl.getEglBaseContext());
        capture = new ScreenCapturerAndroid(permission, new MediaProjection.Callback() {
            @Override public void onStop() { fail("系统已结束屏幕共享。"); }
            @Override public void onCapturedContentResize(int w, int h) {
                if (w > 0 && h > 0 && !format.compatible(w, h))
                    fail("共享范围或方向已变化，请重新选择整个屏幕。");
            }
        });
        var source = videoSource.getCapturerObserver();
        capture.initialize(textures, app, new CapturerObserver() {
            private final android.os.Handler handler = textures.getHandler();
            private long due = -1;
            private final Runnable trailing = () -> {
                due = -1;
                if (closed.get() || !sending) return;
                if (cadence.takePending(sink.frameEpoch())) textures.forceFrame();
            };

            @Override public void onCapturerStarted(boolean ok) {
                source.onCapturerStarted(ok);
                if (!ok) fail("屏幕共享未启动。");
            }
            @Override public void onCapturerStopped() {
                handler.removeCallbacks(trailing);
                source.onCapturerStopped();
            }
            @Override public void onFrameCaptured(VideoFrame frame) {
                if (closed.get() || !sending) return;
                long now = SystemClock.elapsedRealtime();
                long epoch = sink.frameEpoch();
                if (epoch < 1) return;
                var expected = format;
                if (frame.getRotatedWidth() != expected.width() || frame.getRotatedHeight() != expected.height()) return;
                long wait = cadence.delay(epoch, now);
                if (wait > 0) {
                    // MediaProjection may go quiet immediately after an update. Ask the helper
                    // for the latest texture only if no newer frame was delivered by then.
                    long target = now + wait + 4;
                    if (due < 0 || target < due) {
                        if (due >= 0) handler.removeCallbacks(trailing);
                        due = target;
                        handler.postDelayed(trailing, wait + 4);
                    }
                    return;
                }
                if (due >= 0) {
                    handler.removeCallbacks(trailing);
                    due = -1;
                }
                inspectBrightness(frame, epoch, now);
                if (closed.get() || !sending || epoch != sink.frameEpoch()) return;
                long generation = reportGeneration;
                source.onFrameCaptured(frame);
                if (closed.get() || !sending || generation != reportGeneration || epoch != sink.frameEpoch()) return;
                boolean first = captured != epoch;
                captured = epoch;
                if (first) quickReceipt(epoch, generation, 0);
            }
        });
        capture.startCapture(format.width(), format.height(), FrameCadence.CAPTURE_FPS);
        started = true;
        sink.progress("正在协商音视频");
        peer.createOffer(new Op() {
            @Override public void onCreateSuccess(SessionDescription description) {
                submit(() -> peer.setLocalDescription(new Op() {
                    @Override public void onSetSuccess() {
                        submit(() -> {
                            offered = true;
                            if (peer.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) exchange();
                            else queue.schedule(() -> submit(SkydivePeer.this::exchange), 4, TimeUnit.SECONDS);
                        });
                    }
                }, description));
            }
        }, new MediaConstraints());
    }

    private boolean codec(RtpTransceiver tx, RtpCapabilities capabilities, String mime) {
        if (tx == null || capabilities == null) return false;
        var codecs = new ArrayList<RtpCapabilities.CodecCapability>();
        for (var c : capabilities.codecs) if (mime.equalsIgnoreCase(c.mimeType)) codecs.add(c);
        return !codecs.isEmpty() && tx.setCodecPreferences(codecs).isSuccess();
    }

    private void exchange() {
        if (!offered || exchanged || closed.get()) return;
        exchanged = true;
        String sdp = peer.getLocalDescription().description;
        if (!sdp.contains("m=video ") || !sdp.contains("m=application ") || !sdp.contains("H264/90000")) {
            fail("本机无法生成 H.264 视频会话。"); return;
        }
        sink.progress("正在连接 ChatGPT");
        new Thread(() -> {
            try {
                String answer = link.exchange(sdp);
                submit(() -> peer.setRemoteDescription(new Op() {
                    @Override public void onSetSuccess() {
                        submit(() -> {
                            applyBitrate();
                            sink.progress("等待服务确认");
                        });
                    }
                }, new SessionDescription(SessionDescription.Type.ANSWER, answer)));
            } catch (SkydiveLink.Problem rejected) { fail(rejected.getMessage()); }
            catch (Exception offline) { fail("连接 ChatGPT 失败，请检查网络后重试。"); }
        }, "screen-handshake").start();
    }

    // The system recorder and WebRTC may receive different pictures. Sample only the
    // current authorized surface, on its texture thread. Do not cache pixels or log content.
    private void inspectBrightness(VideoFrame frame, long epoch, long now) {
        if (epoch == probeEpoch && now - lastProbe < (blackFrame(epoch) ? 450 : 1700)) return;
        lastProbe = now;
        probeEpoch = epoch;
        try {
            blackEpoch = dark(frame.getBuffer()) ? epoch : -1;
        } catch (RuntimeException unavailable) {
            // An unreadable sample is not evidence that a screen is black.
            blackEpoch = -1;
        }
    }

    private static boolean dark(VideoFrame.Buffer source) {
        int w = source.getWidth(), h = source.getHeight();
        if (source instanceof VideoFrame.TextureBuffer && w > FrameLuma.WIDTH && h > FrameLuma.HEIGHT) {
            // Texture scaling applies a matrix before the GPU-to-CPU readback. The original
            // buffer and video dimensions used for transmission and touch stay unchanged.
            VideoFrame.Buffer preview = null;
            try {
                preview = source.cropAndScale(0, 0, w, h, FrameLuma.WIDTH, FrameLuma.HEIGHT);
                if (preview != null && !darkPlane(preview)) return false;
            } catch (RuntimeException ignored) {
                // Some vendor textures do not support scaling. Fall through to native size.
            } finally { if (preview != null) preview.release(); }
        }
        // Confirm a suspected black frame at full resolution, including fine details.
        return darkPlane(source);
    }

    private static boolean darkPlane(VideoFrame.Buffer frame) {
        VideoFrame.I420Buffer pixels = frame.toI420();
        if (pixels == null) throw new IllegalStateException("No Y plane");
        try {
            return FrameLuma.dark(pixels.getDataY(), pixels.getStrideY(), pixels.getWidth(), pixels.getHeight());
        } finally { pixels.release(); }
    }

    private void applyBitrate() {
        peer.setBitrate(100000, format.startRate(), format.maxRate());
    }

    public void resize(SkydiveOptions.Size next, Runnable changed) {
        submit(() -> {
            if (capture == null || !started) { fail("尚未开始采集画面，请重新共享。"); return; }
            captured = blackEpoch = -1;
            format = next;
            capture.changeCaptureFormat(next.width(), next.height(), FrameCadence.CAPTURE_FPS);
            applyBitrate();
            changed.run();
        });
    }

    private void quickReceipt(long epoch, long generation, int attempt) {
        int delay = FrameCadence.receiptDelay(attempt);
        if (delay < 0 || closed.get()) return;
        try {
            queue.schedule(() -> guarded(() -> {
                if (!sending || !mediaRunning || generation != reportGeneration || captured != epoch
                        || !sink.needsReceipt(epoch)) return;
                report();
                quickReceipt(epoch, generation, attempt + 1);
            }), delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException done) { /* The session ended during capture. */ }
    }

    public void requestSurface(long epoch) {
        submit(() -> {
            if (sending && mediaRunning && textures != null && captured != epoch && epoch > 0
                    && epoch == sink.frameEpoch()) textures.forceFrame();
        });
    }

    private void report() {
        if (!sending || !mediaRunning) return;
        long sequence = ++requestedStats;
        long generation = reportGeneration;
        // MediaProjection need not signal a new buffer on a static screen. Ask the texture
        // helper for the current surface after a window becomes shareable.
        long epoch = sink.frameEpoch();
        if (sending && textures != null && epoch > 0 && (captured != epoch || blackFrame(epoch)))
            textures.forceFrame();
        var source = format;
        long observed = captured;
        peer.getStats(report -> {
            long frames = 0, bytes = 0;
            SkydiveOptions.Size encoded = null;
            for (var stat : report.getStatsMap().values()) {
                if (!"outbound-rtp".equals(stat.getType())) continue;
                Map<String, Object> m = stat.getMembers();
                if (!"video".equals(m.get("kind")) && !"video".equals(m.get("mediaType"))) continue;
                if (m.get("frameWidth") instanceof Number w && m.get("frameHeight") instanceof Number h &&
                        source.compatible(w.intValue(), h.intValue()))
                    encoded = new SkydiveOptions.Size(w.intValue(), h.intValue());
                if (m.get("framesSent") instanceof Number n) frames += n.longValue();
                if (m.get("bytesSent") instanceof Number n) bytes += n.longValue();
            }
            long count = frames, total = bytes;
            var dimensions = encoded;
            submit(() -> {
                // A slow earlier stats callback must never roll back the newest frame counter.
                if (sending && generation == reportGeneration && source == format && sequence > deliveredStats) {
                    deliveredStats = sequence;
                    sink.sent(count, total, observed, source, dimensions);
                }
            });
        });
    }

    private void microphoneError() {
        // The callback runs on WebRTC's worker. Block further starts immediately and let the
        // service close the peer on its own queue, without re-entering JNI from the callback.
        if (closed.get() || !recordFailed.compareAndSet(false, true)) return;
        sending = false;
        fail("麦克风不可用，已结束共享。请检查录音权限或关闭麦克风后用文字任务重试。");
    }

    public void media(boolean on) {
        sending = on && !closed.get() && !recordFailed.get();
        if (!sending) captured = -1;
        submit(() -> {
            if (peer == null || recordFailed.get() || on == mediaRunning || (on && !sending)) return;
            mediaRunning = on;
            reportGeneration++;
            if (reporter != null) { reporter.cancel(false); reporter = null; }
            if (on) reporter = queue.scheduleWithFixedDelay(
                    () -> guarded(this::report), 0, 1, TimeUnit.SECONDS);
            if (!on && audio != null) {
                sound.setMicrophoneMute(true);
                audio.setEnabled(false);
                peer.setAudioRecording(false);
            }
            peer.setAudioPlayout(on);
            video.setEnabled(on);
            if (on && audio != null && !recordFailed.get() && !closed.get()) {
                // Only PeerConnection starts/stops the recorder. Unmute after startup.
                audio.setEnabled(true);
                peer.setAudioRecording(true);
                if (sending && !closed.get() && !recordFailed.get()) sound.setMicrophoneMute(false);
            }
        });
    }

    public void clearPlayback() {
        submit(() -> {
            if (peer == null || !mediaRunning || recordFailed.get()) return;
            peer.setAudioPlayout(false);
            if (sending && !recordFailed.get()) peer.setAudioPlayout(true);
        });
    }

    public void send(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        submit(() -> {
            if (!opened || events == null || events.state() != DataChannel.State.OPEN ||
                    events.bufferedAmount() > 524288 || !events.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false)))
                fail("控制消息未送达，已停止以避免重复执行。");
        });
    }

    @Override public void onStateChange() {
        submit(() -> {
            if (events.state() == DataChannel.State.OPEN) opened = true;
            else if (events.state() == DataChannel.State.CLOSING || events.state() == DataChannel.State.CLOSED)
                fail("控制通道已关闭。");
        });
    }

    @Override public void onMessage(DataChannel.Buffer buffer) {
        if (closed.get() || buffer.data.remaining() > 524288) return;
        String message = StandardCharsets.UTF_8.decode(buffer.data.slice()).toString();
        submit(() -> { opened = true; sink.incoming(message); });
    }
    @Override public void onBufferedAmountChange(long previous) {}
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
        if (state == PeerConnection.IceGatheringState.COMPLETE) submit(this::exchange);
    }
    @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
        if (closed.get()) return;
        switch (state) {
            case DISCONNECTED -> sink.interrupted(true);
            case COMPLETED, CONNECTED -> sink.interrupted(false);
            case FAILED, CLOSED -> fail("音视频连接已断开。");
            default -> { }
        }
    }
    @Override public void onIceCandidate(IceCandidate c) {}
    @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
    @Override public void onIceConnectionReceivingChange(boolean active) {}
    @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
    @Override public void onAddStream(MediaStream stream) {}
    @Override public void onRemoveStream(MediaStream stream) {}
    @Override public void onDataChannel(DataChannel other) {}
    @Override public void onRenegotiationNeeded() {}

    private abstract class Op implements SdpObserver {
        public void onCreateSuccess(SessionDescription sdp) {}
        public void onSetSuccess() {}
        public void onSetFailure(String detail) { fail("服务端与本机音视频参数不兼容。"); }
        public void onCreateFailure(String detail) { fail("无法建立本机音视频通道。"); }
    }

    private void fail(String message) { if (!closed.get()) sink.failed(message); }

    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        sending = false;
        link.stopSending();
        queue.execute(() -> {
            if (audio != null) {
                safe(() -> sound.setMicrophoneMute(true));
                safe(() -> audio.setEnabled(false));
            }
            if (events != null) { safe(events::unregisterObserver); safe(events::close); }
            if (capture != null) {
                if (started) safe(capture::stopCapture);
                else safe(() -> { if (capture.getMediaProjection() != null) capture.getMediaProjection().stop(); });
                safe(capture::dispose);
            }
            if (peer != null) { safe(peer::close); safe(peer::dispose); }
            if (events != null) safe(events::dispose);
            if (video != null) safe(video::dispose);
            if (audio != null) safe(audio::dispose);
            if (videoSource != null) safe(videoSource::dispose);
            if (audioSource != null) safe(audioSource::dispose);
            if (textures != null) safe(textures::dispose);
            if (factory != null) safe(factory::dispose);
            if (sound != null) safe(sound::release);
            if (egl != null) safe(egl::release);
            safe(link::cancel);
        });
        queue.shutdown();
    }

    private static void safe(Runnable cleanup) {
        try { cleanup.run(); } catch (RuntimeException | LinkageError ignored) {}
    }
}
