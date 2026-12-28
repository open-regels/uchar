package dev.uchar.operatondmn;

import java.util.TreeMap;

/** A FEEL expression with the representation of its value and its unit. */
record Val(String code, Rep rep, TreeMap<Units.Atom, Integer> unit) {
    /** a FEEL number, a fraction {n, d}, an ISO date text, a date with its time as a text of fixed length, a text, a boolean */
    enum Rep { DEC, RAT, DATE, TIME, TEXT, BOOL }

    Val(String code, Rep rep) { this(code, rep, Units.none()); }

    boolean number() { return rep == Rep.DEC || rep == Rep.RAT; }

    boolean literal() { return code.matches("-?[\\d.]+"); }

    Val with(TreeMap<Units.Atom, Integer> u) { return new Val(code, rep, u); }
}
