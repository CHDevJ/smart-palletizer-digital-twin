package com.example.demo.domain;

/** A volume max, B balanced, C stability max. Maps to the algorithm server's mode. */
public enum Strategy {
    A("volume"),
    B("balanced"),
    C("stable");

    private final String algorithmMode;

    Strategy(String algorithmMode) {
        this.algorithmMode = algorithmMode;
    }

    public String algorithmMode() {
        return algorithmMode;
    }

    public static Strategy fromAlgorithmMode(String mode) {
        for (Strategy s : values()) {
            if (s.algorithmMode.equals(mode)) return s;
        }
        throw new IllegalArgumentException("Unknown algorithm mode: " + mode);
    }
}
