package uz.sbg.arcus.payment.arcus;

public class ArcusException extends Exception {
    public ArcusException(String message) {
        super(message);
    }

    public ArcusException(String message, Throwable cause) {
        super(message, cause);
    }
}
