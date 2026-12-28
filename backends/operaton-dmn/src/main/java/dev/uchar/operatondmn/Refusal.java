package dev.uchar.operatondmn;

/** A form this backend does not lower. It is always raised; nothing is approximated. */
public final class Refusal extends RuntimeException {
    private final DmnCode code;

    Refusal(DmnCode code, String detail) {
        super(code.id() + ": " + code.sentence() + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")"));
        this.code = code;
    }

    public DmnCode code() { return code; }
}
