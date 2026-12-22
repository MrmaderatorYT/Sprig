package com.ccs.sprig.core.sequencer;

/**
 * Numerical helpers for the randomness tests: complementary error function and the regularized
 * upper incomplete gamma function (chi-square tail probability). Standard series/continued-fraction
 * evaluations; these are statistics, not cryptography.
 */
final class Statistics {
    private Statistics() { }

    /** erfc(x), fractional error below 1.2e-7 everywhere (Chebyshev fit). */
    static double erfc(double x) {
        double z = Math.abs(x), t = 1.0 / (1.0 + 0.5 * z);
        double r = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806
                + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? r : 2.0 - r;
    }

    /** P-value of a chi-square statistic with {@code df} degrees of freedom. */
    static double chiSquareP(double chi, int df) {
        if (df <= 0) return 1.0;
        if (chi <= 0) return 1.0;
        return gammaQ(df / 2.0, chi / 2.0);
    }

    static double gammaQ(double a, double x) {
        if (x < 0 || a <= 0) return 1.0;
        if (x == 0) return 1.0;
        if (x < a + 1) return Math.max(0, 1.0 - seriesP(a, x));
        return continuedQ(a, x);
    }

    private static double seriesP(double a, double x) {
        double ap = a, sum = 1.0 / a, del = sum;
        for (int n = 0; n < 1000; n++) {
            ap += 1; del *= x / ap; sum += del;
            if (Math.abs(del) < Math.abs(sum) * 1e-14) break;
        }
        return sum * Math.exp(-x + a * Math.log(x) - logGamma(a));
    }

    private static double continuedQ(double a, double x) {
        double b = x + 1 - a, c = 1.0 / 1e-300, d = 1.0 / b, h = d;
        for (int i = 1; i < 1000; i++) {
            double an = -i * (i - a);
            b += 2;
            d = an * d + b; if (Math.abs(d) < 1e-300) d = 1e-300;
            c = b + an / c; if (Math.abs(c) < 1e-300) c = 1e-300;
            d = 1.0 / d;
            double del = d * c;
            h *= del;
            if (Math.abs(del - 1) < 1e-14) break;
        }
        return Math.exp(-x + a * Math.log(x) - logGamma(a)) * h;
    }

    /** Lanczos approximation of ln Γ(x) for x > 0. */
    static double logGamma(double x) {
        double[] c = {76.18009172947146, -86.50532032941677, 24.01409824083091, -1.231739572450155, 0.1208650973866179e-2, -0.5395239384953e-5};
        double y = x, tmp = x + 5.5;
        tmp -= (x + 0.5) * Math.log(tmp);
        double ser = 1.000000000190015;
        for (double v : c) ser += v / ++y;
        return -tmp + Math.log(2.5066282746310005 * ser / x);
    }
}
