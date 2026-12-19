package com.autoopsentry.backend.model;

/** Who produced an analysis: the AI engine, or the built-in rules when the AI was unavailable. */
public enum AnalysisSource {
    AI, RULES
}
