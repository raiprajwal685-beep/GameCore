package com.gamecore.performance
/** Explicit allowlist only; never interpolate user input into shell commands. */
interface OptimizationRegistry { fun supportedOperationIds():Set<String> }
