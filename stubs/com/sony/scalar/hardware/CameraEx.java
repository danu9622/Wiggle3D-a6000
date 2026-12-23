package com.sony.scalar.hardware;

/** Compile-only stub. Signatures copied from OpenMemories-Framework stubs. Not packaged in the APK. */
public class CameraEx {
    public static CameraEx open(int id, OpenOptions options) { throw new RuntimeException("stub"); }
    public android.hardware.Camera getNormalCamera() { throw new RuntimeException("stub"); }
    public void release() { throw new RuntimeException("stub"); }
    public void burstableTakePicture() { throw new RuntimeException("stub"); }
    public void cancelTakePicture() { throw new RuntimeException("stub"); }
    public void setShutterListener(ShutterListener l) { throw new RuntimeException("stub"); }
    public void setAutoPictureReviewControl(AutoPictureReviewControl c) { throw new RuntimeException("stub"); }
    public void incrementShutterSpeed() { throw new RuntimeException("stub"); }
    public void decrementShutterSpeed() { throw new RuntimeException("stub"); }
    public void incrementAperture() { throw new RuntimeException("stub"); }
    public void decrementAperture() { throw new RuntimeException("stub"); }
    public ParametersModifier createParametersModifier(android.hardware.Camera.Parameters p) { throw new RuntimeException("stub"); }

    public static class OpenOptions {
        public OpenOptions() { throw new RuntimeException("stub"); }
    }

    public interface ShutterListener {
        int STATUS_OK = 0;
        int STATUS_CANCELED = 1;
        int STATUS_ERROR = 2;
        void onShutter(int status, CameraEx camera);
    }

    public static class AutoPictureReviewControl {
        public AutoPictureReviewControl() { throw new RuntimeException("stub"); }
        public void setPictureReviewTime(int t) { throw new RuntimeException("stub"); }
    }

    public class ParametersModifier {
        public static final String DRIVE_MODE_SINGLE = "single";
        public static final String FOCUS_MODE_MANUAL = "manual";
        public static final String FOCUS_MODE_DMF = "dmf";
        public void setDriveMode(String mode) { throw new RuntimeException("stub"); }
        public android.util.Pair getShutterSpeed() { throw new RuntimeException("stub"); }
        public int getAperture() { throw new RuntimeException("stub"); }
        public int getISOSensitivity() { throw new RuntimeException("stub"); }
        public void setISOSensitivity(int iso) { throw new RuntimeException("stub"); }
        public java.util.List getSupportedISOSensitivities() { throw new RuntimeException("stub"); }
    }
}
