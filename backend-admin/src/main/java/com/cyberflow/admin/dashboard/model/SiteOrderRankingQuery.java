package com.cyberflow.admin.dashboard.model;

import lombok.Data;

/** Filters for the site order ranking. Date ranges are inclusive business dates. */
@Data
public class SiteOrderRankingQuery {
    private int page = 1;
    private int size = 20;
    private String domain;
    private String adminName;
    private String userGroup;
    private String themeName;
    private String siteStartDate;
    private String siteEndDate;
    private String startDate;
    private String endDate;
    private String currency;
    private String sortBy = "total_orders";
    private String sortOrder = "desc";
}
