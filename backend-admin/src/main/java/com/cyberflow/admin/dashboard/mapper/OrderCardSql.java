package com.cyberflow.admin.dashboard.mapper;

/** Prefix-based network hints for masked platform card numbers, not card validation. */
public final class OrderCardSql {
    private OrderCardSql() {}
    // Keep display and filtering on the same expression. More specific ranges
    // precede broader prefixes; absent or insufficient prefixes stay unknown.
    public static final String NUMBER = "REPLACE(REPLACE(TRIM(COALESCE(o.card_number,'')),' ',''),'-','')";
    public static final String PLATFORM = "CASE "
            + "WHEN " + NUMBER + " = '' THEN 'UNKNOWN' "
            + "WHEN " + NUMBER + " LIKE '4%' THEN 'VISA' "
            + "WHEN " + NUMBER + " REGEXP '^(5[1-5]|222[1-9]|22[3-9][0-9]|2[3-6][0-9]{2}|27[01][0-9]|2720)' THEN 'MASTERCARD' "
            + "WHEN " + NUMBER + " REGEXP '^3[47]' THEN 'AMEX' "
            + "WHEN " + NUMBER + " REGEXP '^(6011|64[4-9]|65)' THEN 'DISCOVER' "
            + "WHEN " + NUMBER + " REGEXP '^(352[89]|35[3-7][0-9]|358[0-9])' THEN 'JCB' "
            + "WHEN " + NUMBER + " REGEXP '^(30[0-5]|3095|36|3[89])' THEN 'DINERS' "
            + "WHEN " + NUMBER + " REGEXP '^(62|81)' THEN 'UNIONPAY' "
            + "WHEN " + NUMBER + " REGEXP '^[0-9]{6}' THEN 'OTHER' ELSE 'UNKNOWN' END";
    public static final String MASKED_NUMBER = "CASE WHEN " + NUMBER + " REGEXP '^[0-9]{12,19}$' "
            + "THEN CONCAT(LEFT(" + NUMBER + ",6),REPEAT('*',CHAR_LENGTH(" + NUMBER + ")-10),RIGHT(" + NUMBER + ",4)) "
            + "ELSE o.card_number END";
}
