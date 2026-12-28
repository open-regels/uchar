package dev.uchar.operatondmn;

import java.math.BigDecimal;
import java.math.BigInteger;

/** An exact constant of the generator, in lowest terms with a positive denominator. */
record Fraction(BigInteger num, BigInteger den) {
    static final Fraction ONE = of(1, 1);

    Fraction {
        if (den.signum() == 0) throw new ArithmeticException("a fraction over zero");
        BigInteger g = num.gcd(den);
        if (den.signum() < 0) g = g.negate();
        num = num.divide(g);
        den = den.divide(g);
    }

    static Fraction of(long n, long d) { return new Fraction(BigInteger.valueOf(n), BigInteger.valueOf(d)); }

    /** the text of a number: a decimal or `n/d` */
    static Fraction parse(String text) {
        int slash = text.indexOf('/');
        if (slash >= 0) return new Fraction(new BigInteger(text.substring(0, slash)), new BigInteger(text.substring(slash + 1)));
        BigDecimal d = new BigDecimal(text);
        return d.scale() > 0 ? new Fraction(d.unscaledValue(), BigInteger.TEN.pow(d.scale())) : new Fraction(d.toBigIntegerExact(), BigInteger.ONE);
    }

    Fraction times(Fraction o) { return new Fraction(num.multiply(o.num), den.multiply(o.den)); }

    Fraction over(Fraction o) { return new Fraction(num.multiply(o.den), den.multiply(o.num)); }

    Fraction pow(int e) {
        Fraction p = new Fraction(num.pow(Math.abs(e)), den.pow(Math.abs(e)));
        return e < 0 ? ONE.over(p) : p;
    }

    /** the exact decimal text, or null where there is none */
    String decimal() {
        BigInteger d = den;
        for (int p : new int[] {2, 5})
            while (d.mod(BigInteger.valueOf(p)).signum() == 0) d = d.divide(BigInteger.valueOf(p));
        return d.equals(BigInteger.ONE) ? new BigDecimal(num).divide(new BigDecimal(den)).toPlainString() : null;
    }
}
