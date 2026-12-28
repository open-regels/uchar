package dev.uchar.alefsmi;

/** What this frontend does not translate; nothing is written then. */
public final class SmiRefusal extends RuntimeException {
    private static final long serialVersionUID = 1;

    SmiRefusal(String message) { super(message); }
}
