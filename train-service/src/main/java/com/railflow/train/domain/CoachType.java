package com.railflow.train.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Travel classes with a simple distance-based fare model: base + perKm * distance (rounded to the rupee). */
public enum CoachType {
    SL("Sleeper", "40", "0.55"),
    CC("AC Chair Car", "60", "1.20"),
    AC3("AC 3 Tier", "80", "1.45"),
    AC2("AC 2 Tier", "120", "2.10"),
    AC1("AC First Class", "200", "3.50");

    private final String label;
    private final BigDecimal base;
    private final BigDecimal perKm;

    CoachType(String label, String base, String perKm) {
        this.label = label;
        this.base = new BigDecimal(base);
        this.perKm = new BigDecimal(perKm);
    }

    public String label() {
        return label;
    }

    public BigDecimal fareFor(int distanceKm) {
        return base.add(perKm.multiply(BigDecimal.valueOf(distanceKm))).setScale(0, RoundingMode.HALF_UP);
    }
}
