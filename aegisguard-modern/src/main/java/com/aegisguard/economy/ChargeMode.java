package com.aegisguard.economy;

/**
 * How a charge treats the staff bypass permission {@code aegis.admin.bypass}.
 * Callers choose explicitly. A default of "skip the charge" minted money wherever
 * a later refund paid the amount back.
 */
public enum ChargeMode {
    /**
     * Money is consumed and never returned. Staff with {@code aegis.admin.bypass}
     * may skip the charge.
     */
    SINK,

    /**
     * The caller may refund this charge, so bypass is never applied.
     */
    REFUNDABLE
}
