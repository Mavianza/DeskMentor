package deskmentor;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe coordinator for live screen frames, pinned instruction snapshots,
 * single-active-instruction state, revision flow, and idempotent completion recording.
 */
final class StepSync {
    private static final int DEFAULT_FRAME_HISTORY = 16;

    enum Phase {
        WAITING_OUTCOME,
        NEEDS_REVISION
    }

    enum InstructionStatus {
        ACCEPTED,
        REVISED,
        DUPLICATE_IGNORED,
        REJECTED_ACTIVE_EXISTS,
        REJECTED_ALREADY_DONE,
        REJECTED_STALE_REVISION,
        REJECTED_NOT_NEEDS_REVISION,
        REJECTED_MISSING_SNAPSHOT,
        REJECTED_INVALID
    }

    enum OutcomeStatus {
        RECORDED_SEND_DONE,
        ALREADY_RECORDED_RESEND_DONE,
        RECORD_FAILED,
        RECORD_IN_PROGRESS,
        MARKED_NEEDS_REVISION,
        ALREADY_NEEDS_REVISION,
        IGNORED_STALE
    }

    record ActiveInstruction(
            String stepId,
            int revision,
            int frameId,
            Float x,
            Float y,
            String text,
            BufferedImage snapshot,
            Phase phase,
            boolean uncertainAfterReconnect) {
    }

    @FunctionalInterface
    interface StepRecorder {
        boolean record(ActiveInstruction instruction) throws Exception;
    }

    private final int maxFrameHistory;
    private final LinkedHashMap<Integer, BufferedImage> frameHistory;
    private final Map<String, Integer> completedSteps = new HashMap<>();

    private int highestFrameId;
    private int currentLiveFrameId;
    private ActiveInstruction active;
    private boolean recordingInProgress;
    private boolean disconnectedWhileActive;

    StepSync() {
        this(DEFAULT_FRAME_HISTORY);
    }

    StepSync(int maxFrameHistory) {
        if (maxFrameHistory < 1) {
            throw new IllegalArgumentException("maxFrameHistory harus >= 1.");
        }
        this.maxFrameHistory = maxFrameHistory;
        this.frameHistory = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, BufferedImage> eldest) {
                return size() > StepSync.this.maxFrameHistory;
            }
        };
    }

    synchronized boolean registerFrame(int frameId, BufferedImage image) {
        if (frameId <= 0 || image == null || frameId <= highestFrameId) {
            return false;
        }
        highestFrameId = frameId;
        currentLiveFrameId = frameId;
        frameHistory.put(frameId, copyImage(image));
        return true;
    }

    synchronized void clearLiveFrame() {
        currentLiveFrameId = 0;
    }

    synchronized boolean isCurrentFrame(int frameId) {
        return frameId > 0 && frameId == currentLiveFrameId;
    }

    synchronized int currentLiveFrameId() {
        return currentLiveFrameId;
    }

    synchronized int highestFrameId() {
        return highestFrameId;
    }

    synchronized BufferedImage snapshotFor(int frameId) {
        if (active != null && active.frameId() == frameId) {
            return active.snapshot();
        }
        return frameHistory.get(frameId);
    }

    synchronized ActiveInstruction activeInstruction() {
        return active;
    }

    synchronized boolean isRecorded(String stepId) {
        return stepId != null && completedSteps.containsKey(stepId);
    }

    synchronized InstructionStatus acceptInstruction(
            String stepId,
            int revision,
            int frameId,
            Float x,
            Float y,
            String text) {
        if (stepId == null || stepId.isBlank() || revision < 1 || frameId <= 0
                || text == null || text.isBlank()) {
            return InstructionStatus.REJECTED_INVALID;
        }
        if ((x == null) != (y == null)
                || (x != null && (!(x >= 0f && x <= 1f) || !(y >= 0f && y <= 1f)))) {
            return InstructionStatus.REJECTED_INVALID;
        }
        if (completedSteps.containsKey(stepId)) {
            return InstructionStatus.REJECTED_ALREADY_DONE;
        }
        boolean wasRevision = false;
        if (active != null) {
            if (!active.stepId().equals(stepId)) {
                return InstructionStatus.REJECTED_ACTIVE_EXISTS;
            }
            if (revision == active.revision()) {
                return InstructionStatus.DUPLICATE_IGNORED;
            }
            if (revision < active.revision()) {
                return InstructionStatus.REJECTED_STALE_REVISION;
            }
            if (active.phase() != Phase.NEEDS_REVISION || recordingInProgress) {
                return InstructionStatus.REJECTED_NOT_NEEDS_REVISION;
            }
            wasRevision = true;
        }
        BufferedImage snapshot = snapshotFor(frameId);
        if (snapshot == null) {
            return InstructionStatus.REJECTED_MISSING_SNAPSHOT;
        }
        active = new ActiveInstruction(
                stepId,
                revision,
                frameId,
                x,
                y,
                text.strip(),
                snapshot,
                Phase.WAITING_OUTCOME,
                false);
        disconnectedWhileActive = false;
        return wasRevision ? InstructionStatus.REVISED : InstructionStatus.ACCEPTED;
    }

    synchronized OutcomeStatus markNotYet(String stepId, int revision) {
        if (stepId == null || active == null || recordingInProgress
                || !active.stepId().equals(stepId) || active.revision() != revision) {
            return OutcomeStatus.IGNORED_STALE;
        }
        if (active.phase() == Phase.NEEDS_REVISION) {
            return OutcomeStatus.ALREADY_NEEDS_REVISION;
        }
        active = new ActiveInstruction(
                active.stepId(),
                active.revision(),
                active.frameId(),
                active.x(),
                active.y(),
                active.text(),
                active.snapshot(),
                Phase.NEEDS_REVISION,
                false);
        return OutcomeStatus.MARKED_NEEDS_REVISION;
    }

    OutcomeStatus confirmDone(String stepId, int revision, StepRecorder recorder) {
        Objects.requireNonNull(recorder, "recorder");
        ActiveInstruction candidate;
        synchronized (this) {
            if (stepId == null || revision < 1) {
                return OutcomeStatus.IGNORED_STALE;
            }
            Integer doneRev = completedSteps.get(stepId);
            if (doneRev != null) {
                return doneRev == revision
                        ? OutcomeStatus.ALREADY_RECORDED_RESEND_DONE
                        : OutcomeStatus.IGNORED_STALE;
            }
            if (active == null
                    || !active.stepId().equals(stepId)
                    || active.revision() != revision
                    || active.phase() != Phase.WAITING_OUTCOME) {
                return OutcomeStatus.IGNORED_STALE;
            }
            if (recordingInProgress) {
                return OutcomeStatus.RECORD_IN_PROGRESS;
            }
            recordingInProgress = true;
            candidate = active;
        }

        boolean recorded = false;
        try {
            recorded = recorder.record(candidate);
        } catch (Exception ignored) {
            recorded = false;
        }

        synchronized (this) {
            recordingInProgress = false;
            if (!recorded) {
                return OutcomeStatus.RECORD_FAILED;
            }
            completedSteps.put(candidate.stepId(), candidate.revision());
            if (active != null
                    && active.stepId().equals(candidate.stepId())
                    && active.revision() == candidate.revision()) {
                active = null;
                disconnectedWhileActive = false;
            }
            return OutcomeStatus.RECORDED_SEND_DONE;
        }
    }

    synchronized ActiveInstruction onPeerDisconnected() {
        if (active != null) {
            disconnectedWhileActive = true;
        }
        return active;
    }

    synchronized ActiveInstruction onPeerRejoined(boolean peerStateConfirmed) {
        if (active == null) {
            disconnectedWhileActive = false;
            return null;
        }
        if (peerStateConfirmed) {
            disconnectedWhileActive = false;
            if (active.uncertainAfterReconnect()) {
                active = new ActiveInstruction(
                        active.stepId(),
                        active.revision(),
                        active.frameId(),
                        active.x(),
                        active.y(),
                        active.text(),
                        active.snapshot(),
                        active.phase(),
                        false);
            }
        } else if (disconnectedWhileActive && !active.uncertainAfterReconnect()) {
            active = new ActiveInstruction(
                    active.stepId(),
                    active.revision(),
                    active.frameId(),
                    active.x(),
                    active.y(),
                    active.text(),
                    active.snapshot(),
                    active.phase(),
                    true);
        }
        return active;
    }

    synchronized void clearUncertainActive() {
        if (active != null && active.uncertainAfterReconnect() && !recordingInProgress) {
            active = null;
            disconnectedWhileActive = false;
        }
    }

    static BufferedImage copyImage(BufferedImage source) {
        BufferedImage copy = new BufferedImage(
                source.getWidth(),
                source.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return copy;
    }
}
