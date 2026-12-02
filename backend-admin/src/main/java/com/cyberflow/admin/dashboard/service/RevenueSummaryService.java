package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.common.SharedDataFields;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Implements the accounting rules from monthly_revenue_conversion.py on live data. */
@Service
@RequiredArgsConstructor
public class RevenueSummaryService {
    private final RevenueMapper revenueMapper;
    private final CrawlerConfigService configService;
    private final DataScopeService dataScopeService;
    private final ObjectMapper objectMapper;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal BATCH_SITE_MIDDLE_THRESHOLD = new BigDecimal("50000");
    private static final BigDecimal BATCH_SITE_HIGH_THRESHOLD = new BigDecimal("150000");
    private static final BigDecimal BATCH_SITE_LOW_RATE = new BigDecimal("0.02");
    private static final BigDecimal BATCH_SITE_MIDDLE_RATE = new BigDecimal("0.04");
    private static final BigDecimal BATCH_SITE_HIGH_RATE = new BigDecimal("0.06");
    private static final BigDecimal LEADER_COMMISSION_RATE = new BigDecimal("0.02");
    private static final BigDecimal REGULAR_LOW_THRESHOLD = new BigDecimal("30000");
    private static final BigDecimal REGULAR_MIDDLE_THRESHOLD = new BigDecimal("80000");
    private static final BigDecimal REGULAR_LOW_RATE = new BigDecimal("0.03");
    private static final BigDecimal REGULAR_MIDDLE_RATE = new BigDecimal("0.05");
    private static final BigDecimal REGULAR_HIGH_RATE = new BigDecimal("0.08");

    public Map<String, Object> summarize(String rawUserGroup, String startDate, String endDate) {
        return summarize(rawUserGroup, startDate, endDate, null);
    }

    public Map<String, Object> summarize(String rawUserGroup, String startDate, String endDate,
                                         String siteCreatedMonth) {
        String userGroup = normalizeGroup(rawUserGroup);
        var scope = dataScopeService.current();
        String ownerName = scope.ownerFilterFor("performance.");
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        String effectiveStart = startDate == null || startDate.isBlank()
                ? today.withDayOfMonth(1).toString() : startDate;
        String effectiveEnd = endDate == null || endDate.isBlank()
                ? today.toString() : endDate;
        String effectiveSiteCreatedMonth = normalizeMonth(siteCreatedMonth, today);
        long periodDays = ChronoUnit.DAYS.between(
                LocalDate.parse(effectiveStart), LocalDate.parse(effectiveEnd)) + 1;
        if (periodDays <= 0) throw new IllegalArgumentException("结束日期不能早于开始日期");
        Map<String, Object> config = configService.getRevenueConfig();
        RevenueSettlementPolicy policy = RevenueSettlementPolicy.from(config);
        BigDecimal exchangeRate = decimal(config.get("exchangeRate"), "6.73");
        BigDecimal factor = decimal(config.get("rateFactor"), "0.42");
        Map<String, String> teacherMap = stringMap(config.get("teacherMap"));
        Map<String, String> leaderMap = stringMap(config.get("leaderConfig"));
        // Sites synced before the alias merge map was configured (or a
        // leader/teacher name typed in the config) can still carry an alias, so
        // names are normalized through the merge map before they are compared.
        Map<String, List<String>> mergeMap = stringListMap(config.get("userMergeMap"));
        Set<String> departedEmployees = stringSet(config.get("departedEmployees"));
        List<String> teacherSuffixes = scope.administrator()
                ? List.of()
                : teacherSuffixes(scope.ownerNamesFor("performance."), teacherMap);

        Map<AccountKey, AccountStats> accounts = loadAccounts(
                userGroup, ownerName, teacherSuffixes, effectiveStart, effectiveEnd, policy);
        if (!policy.specialChannels().isEmpty()) {
            for (var row : revenueMapper.syncedSpecialOrderCounts(
                    userGroup, ownerName, teacherSuffixes, effectiveStart, effectiveEnd, policy.specialChannels())) {
                var key = new AccountKey(text(row, "admin_name"), text(row, "user_group"));
                var account = accounts.computeIfAbsent(key, ignored -> new AccountStats(key.adminName()));
                account.group = key.group();
                account.syncedSpecialOrders = number(row.get("special_orders")).longValue();
            }
        }

        Map<String, PersonStats> people = new LinkedHashMap<>();
        for (AccountStats account : accounts.values()) {
            PersonStats person = people.computeIfAbsent(account.adminName, PersonStats::new);
            person.groups.add(account.group);
            person.accounts.add(account.adminName);
            person.totalOrders += account.totalOrders;
            person.validOrders += account.validOrders;
            person.regularValidOrders += account.regularValidOrders;
            person.batchValidOrders += account.batchValidOrders;
            person.successfulOrders += account.successfulOrders;
            person.specialOrders += account.specialOrders;
            person.syncedSpecialOrders += account.syncedSpecialOrders;
            person.specialAmount = person.specialAmount.add(account.specialAmount);
            person.standaloneOrders += account.standaloneOrders;
            person.batchOrders += account.batchOrders;
            person.copyOrders += account.copyOrders;
            person.siteCount += account.siteCount;
            person.batchSiteCount += account.batchSiteCount;
            person.validOrderedSiteCount += account.validOrderedSiteCount;
            mergeCounts(person.categoryOrders, account.categoryOrders);
            mergeCounts(person.categoryOrderedSites, account.categoryOrderedSites);
            mergeCounts(person.countryOrders, account.countryOrders);
            person.originalAmount = person.originalAmount.add(account.originalAmount);
            person.batchSiteAmount = person.batchSiteAmount.add(account.batchSiteAmount);
            if (!isTeacherSuffixAccount(account.adminName, teacherMap)) {
                person.commissionEligible = true;
            }
        }

        // A mentor may have no direct order/site row while the mapped intern
        // does. Create the mentor bucket from ownership so the intern amount
        // can still be synchronized into the mentor's commission.
        if (!scope.administrator()) {
            for (String owner : scope.ownerNamesFor("performance.")) {
                PersonStats mentor = people.computeIfAbsent(owner, PersonStats::new);
                mentor.commissionEligible = true;
            }
        }

        // Reference behavior: intern orders stay with the intern; only paid amount is synchronized to mentor.
        for (AccountStats account : accounts.values()) {
            for (Map.Entry<String, String> rule : teacherMap.entrySet()) {
                if (hasSuffix(account.adminName, rule.getValue())) {
                    PersonStats mentor = people.get(rule.getKey());
                    if (mentor != null) {
                        mentor.syncedAmount = mentor.syncedAmount.add(account.originalAmount);
                        mentor.syncedSpecialAmount = mentor.syncedSpecialAmount.add(account.specialAmount);
                        mentor.syncedBatchSiteAmount = mentor.syncedBatchSiteAmount.add(account.batchSiteAmount);
                        mentor.commissionEligible = true;
                    }
                    break;
                }
            }
        }

        // Leaders (configured in leaderConfig) build batch sites only. Some of
        // their sites are still tagged as single builds because of data
        // quality, so the leader's own paid amount is counted as batch-site
        // revenue and feeds the batch commission tiers. Amount synchronized
        // from interns is untouched: it keeps whatever site tag the intern's
        // orders carry. A leader who is also a mentor is skipped here, because
        // their synced intern amounts must keep the intern's own site tag.
        Set<String> mentorNames = new HashSet<>();
        for (String mentor : teacherMap.keySet()) {
            mentorNames.add(realName(mentor, mergeMap));
        }
        Set<String> leaderNames = new HashSet<>();
        for (String leader : leaderMap.values()) {
            leaderNames.add(realName(leader, mergeMap));
        }
        for (PersonStats person : people.values()) {
            if (leaderNames.contains(person.realName) && !mentorNames.contains(person.realName)) {
                person.batchSiteCount = person.siteCount;
                // Special-channel amounts are priced separately by the current
                // algorithm; only ordinary revenue feeds the batch-site tiers.
                person.batchSiteAmount = person.originalAmount.subtract(person.specialAmount);
            }
        }

        List<Map<String, Object>> personal = new ArrayList<>();
        Map<String, BigDecimal> personalCommissionByName = new HashMap<>();
        for (PersonStats person : people.values()) {
            BigDecimal successAmount = person.originalAmount.add(person.syncedAmount);
            BigDecimal batchSiteAmount = person.batchSiteAmount.add(person.syncedBatchSiteAmount);
            BigDecimal specialAmount = person.specialAmount.add(person.syncedSpecialAmount);
            BigDecimal regularAmount = successAmount.subtract(batchSiteAmount).subtract(specialAmount).max(BigDecimal.ZERO);
            BigDecimal recoveredAmount = policy.recoveredAmount(successAmount, specialAmount, factor);
            BigDecimal regularCommissionBase = regularAmount.multiply(factor).multiply(exchangeRate);
            BigDecimal regularCommission = regularCommissionBase.multiply(regularCommissionRate(regularCommissionBase));
            BigDecimal batchCommissionBase = batchSiteAmount.multiply(factor).multiply(exchangeRate);
            BigDecimal batchCommissionRate = batchSiteCommissionRate(batchCommissionBase);
            BigDecimal batchCommission = batchCommissionBase.multiply(batchCommissionRate);
            BigDecimal specialCommissionBase = policy.recoveredAmount(specialAmount, specialAmount, factor)
                    .multiply(exchangeRate);
            BigDecimal specialCommissionRate = regularCommissionRate(specialCommissionBase);
            BigDecimal specialCommission = specialCommissionBase.multiply(specialCommissionRate);
            BigDecimal totalCommission = regularCommission.add(batchCommission).add(specialCommission);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("user_group", String.join(",", person.groups));
            item.put("real_name", person.realName);
            item.put("accounts", String.join(",", person.accounts));
            item.put("total_orders", person.totalOrders);
            item.put("successful_orders", person.successfulOrders);
            if (person.specialOrders > 0) {
                item.put("successful_orders", BigDecimal.valueOf(person.successfulOrders)
                        .add(BigDecimal.valueOf(person.specialOrders).multiply(SpecialChannelImportService.SUCCESS_RATE)));
            }
            item.put("special_channel_orders", person.specialOrders);
            item.put("synced_special_channel_orders", policy.specialChannels().isEmpty() ? null : person.syncedSpecialOrders);
            item.put("special_channel_successful_orders", BigDecimal.valueOf(person.specialOrders)
                    .multiply(SpecialChannelImportService.SUCCESS_RATE));
            item.put("special_channel_amount", money(person.specialAmount));
            item.put("special_channel_synced_amount", money(person.syncedSpecialAmount));
            item.put("recovered_successful_amount", money(recoveredAmount));
            item.put("regular_commission_base_rmb", money(regularCommissionBase));
            item.put("special_channel_commission_base_rmb", money(specialCommissionBase));
            item.put("special_channel_commission_rate", specialCommissionRate);
            item.put("special_channel_commission_rmb", person.commissionEligible ? money(specialCommission) : null);
            item.put("deduplicated_orders", person.totalOrders);
            item.put("valid_deduplicated_orders", person.validOrders);
            item.put("original_amount", money(person.originalAmount.subtract(person.specialAmount)));
            item.put("synced_amount", money(person.syncedAmount));
            item.put("successful_amount", money(successAmount));
            item.put("recovered_successful_amount_rmb", money(recoveredAmount.multiply(exchangeRate)));
            item.put("site_count", person.siteCount);
            item.put("batch_site_count", person.batchSiteCount);
            item.put("batch_site_amount", money(batchSiteAmount));
            item.put("batch_site_commission_base_rmb", money(batchCommissionBase));
            item.put("batch_site_commission_rate", batchCommissionRate);
            item.put("regular_commission_rmb", person.commissionEligible ? money(regularCommission) : null);
            item.put("batch_site_commission_rmb", person.commissionEligible ? money(batchCommission) : null);
            item.put("valid_ordered_site_count", person.validOrderedSiteCount);
            item.put("order_conversion_rate", percent(person.validOrders, person.siteCount));
            item.put("site_conversion_rate", percent(person.validOrderedSiteCount, person.siteCount));
            item.put("hundred_site_conversion_rate",
                    hundredSiteConversionRate(person.regularValidOrders, person.siteCount - person.batchSiteCount, periodDays));
            item.put("batch_hundred_site_conversion_rate",
                    hundredSiteConversionRate(person.batchValidOrders, person.batchSiteCount, periodDays));
            item.put("commission_rmb", person.commissionEligible ? money(totalCommission) : null);
            item.put("total_member_commission_rmb", person.commissionEligible ? money(totalCommission) : null);
            item.put("classification_breakdown", classificationBreakdown(
                    person.standaloneOrders, person.batchOrders, person.copyOrders));
            item.put("category_breakdown", categoryOrderBreakdown(
                    person.categoryOrders, person.categoryOrderedSites, person.totalOrders));
            item.put("customer_country_breakdown", countryBreakdown(person.countryOrders));
            if (person.commissionEligible) personalCommissionByName.put(person.realName, money(totalCommission));
            personal.add(item);
        }
        Set<Map<String, Object>> departedRows = Collections.newSetFromMap(new IdentityHashMap<>());
        personal.stream()
                .filter(row -> departedEmployees.contains(text(row, "real_name").trim()))
                .forEach(departedRows::add);
        if (!scope.administrator()) {
            personal.forEach(row -> {
                if (!isOwnPerformanceAccount(text(row, "real_name"), scope.ownerName(), teacherMap)) {
                    SharedDataFields.retainPerformanceFields(row, scope);
                }
            });
        }
        BigDecimal totalMemberCommission = personal.stream()
                .map(row -> number(row.get("total_member_commission_rmb")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        personal.removeIf(departedRows::contains);
        sortByValidDeduplicatedOrders(personal);

        List<Map<String, Object>> leaders = new ArrayList<>();
        if (scope.administrator()) {
            Map<AccountKey, AccountStats> leaderAccounts = accounts;
            String leaderTotalsGroup = userGroup;
            Map<String, Map<String, Object>> groupOrderTotals = new HashMap<>();
            for (Map<String, Object> row : revenueMapper.groupOrderStats(
                    leaderTotalsGroup, effectiveStart, effectiveEnd)) {
                groupOrderTotals.put(text(row, "user_group"), row);
            }
            Map<String, Map<String, Long>> groupCategoryOrders = new HashMap<>();
            Map<String, Map<String, Long>> groupCategorySites = new HashMap<>();
            for (Map<String, Object> row : revenueMapper.groupOrderCategoryStats(
                    leaderTotalsGroup, effectiveStart, effectiveEnd)) {
                String group = text(row, "user_group");
                String category = categoryName(row.get("category_name"));
                groupCategoryOrders.computeIfAbsent(group, ignored -> new LinkedHashMap<>())
                        .put(category, number(row.get("order_count")).longValue());
                groupCategorySites.computeIfAbsent(group, ignored -> new LinkedHashMap<>())
                        .put(category, number(row.get("ordered_site_count")).longValue());
            }
            Map<String, Map<String, Long>> groupCountryTotals = new HashMap<>();
            for (Map<String, Object> row : revenueMapper.groupOrderCountryStats(
                    leaderTotalsGroup, effectiveStart, effectiveEnd)) {
                groupCountryTotals.computeIfAbsent(text(row, "user_group"), ignored -> new LinkedHashMap<>())
                        .merge(countryName(row.get("customer_country")),
                                number(row.get("order_count")).longValue(), Long::sum);
            }

            Map<String, Map<String, Object>> channelTotals = new HashMap<>();
            if (policy.automaticChannelPricingEnabled() && !policy.specialChannels().isEmpty()) {
                for (Map<String, Object> row : revenueMapper.groupChannelOrderStats(
                        userGroup, null, List.of(), effectiveStart, effectiveEnd, policy.specialChannels())) {
                    channelTotals.put(text(row, "user_group"), row);
                }
            }
            Set<String> currentGroups = new TreeSet<>(groupOrderTotals.keySet());
            leaderAccounts.values().stream().map(account -> account.group)
                    .filter(group -> group != null && !group.isBlank()).forEach(currentGroups::add);
            for (String group : currentGroups) {
                if (userGroup != null && !userGroup.equals(group)) continue;
                List<AccountStats> members = leaderAccounts.values().stream().filter(a -> group.equals(a.group)).toList();
                Map<String, Object> groupTotals = groupOrderTotals.getOrDefault(group, Map.of());
                Map<String, Object> channels = channelTotals.getOrDefault(group, Map.of());
                BigDecimal manualSpecial = members.stream()
                        .map(account -> account.specialAmount.subtract(account.channelSpecialAmount))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal groupSpecialAmount = manualSpecial.add(policy.specialAmount(number(channels.get("special_orders")).longValue()));
                BigDecimal originalAmount = number(groupTotals.get("original_amount"))
                        .subtract(number(channels.get("paid_amount"))).add(groupSpecialAmount);
                String leaderName = leaderMap.getOrDefault(group, group + "组组长");
                BigDecimal leaderPersonalAmount = personalSuccessfulAmount(leaderName, members, teacherMap);
                BigDecimal leaderSpecialAmount = personalAmount(leaderName, members, teacherMap, true);
                BigDecimal commissionBaseAmount = originalAmount.subtract(groupSpecialAmount)
                        .subtract(leaderPersonalAmount.subtract(leaderSpecialAmount)).max(BigDecimal.ZERO);
                BigDecimal specialCommissionBaseAmount = groupSpecialAmount.subtract(leaderSpecialAmount).max(BigDecimal.ZERO);
                BigDecimal recoveredBase = commissionBaseAmount.multiply(factor);
                BigDecimal recoveredSpecialBase = policy.recoveredAmount(specialCommissionBaseAmount, specialCommissionBaseAmount, factor);
                BigDecimal recoveredAmount = policy.recoveredAmount(originalAmount, groupSpecialAmount, factor);
                long sites = members.stream().mapToLong(a -> a.siteCount).sum();
                long batchSites = members.stream().mapToLong(a -> a.batchSiteCount).sum();
                long validOrderedSites = members.stream().mapToLong(a -> a.validOrderedSiteCount).sum();
                long orders = number(groupTotals.get("total_orders")).longValue();
                long validOrders = number(groupTotals.get("valid_orders")).longValue();
                BigDecimal leaderNormalCommission = recoveredBase
                        .multiply(exchangeRate)
                        .multiply(LEADER_COMMISSION_RATE);
                BigDecimal leaderSpecialCommission = recoveredSpecialBase.multiply(exchangeRate).multiply(LEADER_COMMISSION_RATE);
                BigDecimal leaderCommission = leaderNormalCommission.add(leaderSpecialCommission);
                // The leader also earns their own personal commission computed
                // in the personal-performance section (regular + batch + special).
                // Normalize the configured name first so a merged account name
                // still matches the personal performance row.
                BigDecimal leaderPersonalCommission = personalCommissionByName.getOrDefault(
                        realName(leaderName, mergeMap), BigDecimal.ZERO);
                BigDecimal leaderTotalCommission = leaderCommission.add(leaderPersonalCommission);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("user_group", group);
                item.put("leader_name", leaderName);
                item.put("member_count", members.stream().map(a -> a.adminName).distinct().count());
                item.put("site_count", sites);
                item.put("deduplicated_orders", orders);
                item.put("valid_deduplicated_orders", validOrders);
                item.put("special_channel_orders", policy.automaticChannelPricingEnabled()
                        ? number(channels.get("special_orders")).longValue()
                        : members.stream().mapToLong(a -> a.specialOrders).sum());
                item.put("synced_special_channel_orders", policy.specialChannels().isEmpty() ? null
                        : members.stream().mapToLong(a -> a.syncedSpecialOrders).sum());
                item.put("valid_ordered_site_count", validOrderedSites);
                item.put("original_amount", money(originalAmount));
                item.put("recovered_successful_amount_rmb", money(recoveredAmount.multiply(exchangeRate)));
                item.put("leader_personal_amount", money(leaderPersonalAmount));
                // Paid amounts synchronized to the leader from their interns
                // (teacherMap mentor). Still counted in personal commission and
                // (per the current rule) in the group commission base as well.
                PersonStats leaderPerson = people.get(leaderName);
                item.put("synced_amount", money(leaderPerson == null ? BigDecimal.ZERO : leaderPerson.syncedAmount));
                item.put("special_channel_synced_amount",
                        money(leaderPerson == null ? BigDecimal.ZERO : leaderPerson.syncedSpecialAmount));
                item.put("commission_base_amount", money(commissionBaseAmount));
                item.put("recovered_commission_base_amount", money(recoveredBase));
                item.put("recovered_special_commission_base_amount", money(recoveredSpecialBase));
                item.put("recovered_successful_amount", money(recoveredAmount));
                item.put("order_conversion_rate", percent(validOrders, sites));
                item.put("site_conversion_rate", percent(validOrderedSites, sites));
                item.put("hundred_site_conversion_rate",
                        hundredSiteConversionRate(number(groupTotals.get("regular_valid_orders")).longValue(), sites - batchSites, periodDays));
                item.put("batch_hundred_site_conversion_rate",
                        hundredSiteConversionRate(number(groupTotals.get("batch_valid_orders")).longValue(), batchSites, periodDays));
                item.put("leader_commission_rmb", money(leaderCommission));
                item.put("leader_normal_commission_rmb", money(leaderNormalCommission));
                item.put("leader_special_channel_commission_rmb", money(leaderSpecialCommission));
                item.put("leader_personal_commission_rmb", money(leaderPersonalCommission));
                item.put("leader_total_commission_rmb", money(leaderTotalCommission));
                item.put("classification_breakdown", classificationBreakdown(
                        number(groupTotals.get("standalone_orders")).longValue(),
                        number(groupTotals.get("batch_orders")).longValue(),
                        number(groupTotals.get("copy_orders")).longValue()));
                item.put("category_breakdown", categoryOrderBreakdown(
                        groupCategoryOrders.getOrDefault(group, Map.of()),
                        groupCategorySites.getOrDefault(group, Map.of()), orders));
                item.put("customer_country_breakdown", countryBreakdown(
                        groupCountryTotals.getOrDefault(group, Map.of())));
                leaders.add(item);
            }
        }
        BigDecimal totalLeaderGroupCommission = leaders.stream()
                .map(row -> number(row.get("leader_commission_rmb")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalLeaderCommission = leaders.stream()
                .map(row -> number(row.get("leader_total_commission_rmb")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Orders are matched to the owning site's domain.  Do not use the order
        // platform/group here: a site can contain orders imported by the other
        // platform and those orders must still contribute to the site's cohort.
        Map<String, DomainOrderStats> domainOrders = new HashMap<>();
        for (Map<String, Object> row : revenueMapper.revenueOrdersByDomain(effectiveStart, effectiveEnd, ownerName, teacherSuffixes)) {
            DomainOrderStats stats = domainOrders.computeIfAbsent(domain(text(row, "product_host")), ignored -> new DomainOrderStats());
            stats.totalOrders += number(row.get("total_orders")).longValue();
            stats.validOrders += number(row.get("valid_orders")).longValue();
            stats.successfulOrders += number(row.get("successful_orders")).longValue();
            stats.successfulAmount = stats.successfulAmount.add(number(row.get("successful_amount")));
        }
        if (policy.automaticChannelPricingEnabled() && !policy.specialChannels().isEmpty()) {
            for (Map<String, Object> row : revenueMapper.domainChannelOrderStats(
                    null, ownerName, teacherSuffixes, effectiveStart, effectiveEnd, policy.specialChannels())) {
                DomainOrderStats stats = domainOrders.computeIfAbsent(domain(text(row, "product_host")), ignored -> new DomainOrderStats());
                long count = number(row.get("special_orders")).longValue();
                stats.successfulOrders += count - number(row.get("paid_orders")).longValue();
                BigDecimal specialAmount = policy.specialAmount(count);
                stats.specialAmount = stats.specialAmount.add(specialAmount);
                stats.successfulAmount = stats.successfulAmount.subtract(number(row.get("paid_amount"))).add(specialAmount);
            }
        }
        for (Map<String, Object> row : revenueMapper.revenueOrderCountriesByDomain(
                effectiveStart, effectiveEnd, ownerName, teacherSuffixes)) {
            DomainOrderStats stats = domainOrders.computeIfAbsent(
                    domain(text(row, "product_host")), ignored -> new DomainOrderStats());
            stats.countryOrders.merge(countryName(row.get("customer_country")),
                    number(row.get("order_count")).longValue(), Long::sum);
        }
        Map<String, MonthlyStats> monthlyStats = new LinkedHashMap<>();
        for (Map<String, Object> site : revenueMapper.revenueSites(userGroup, ownerName, teacherSuffixes, effectiveSiteCreatedMonth)) {
            String admin = text(site, "admin_name");
            String group = text(site, "user_group");
            String month = text(site, "site_month");
            if (!effectiveSiteCreatedMonth.equals(month)) continue;
            MonthlyStats stats = monthlyStats.computeIfAbsent(group + "|" + month + "|" + admin,
                    ignored -> new MonthlyStats(group, month, admin));
            stats.siteCount++;
            DomainOrderStats order = domainOrders.get(domain(text(site, "site_domain")));
            if (order != null && order.totalOrders > 0) {
                stats.totalOrders += order.totalOrders;
                stats.validOrders += order.validOrders;
                stats.successfulOrders += order.successfulOrders;
                stats.successfulAmount = stats.successfulAmount.add(order.successfulAmount);
                stats.specialAmount = stats.specialAmount.add(order.specialAmount);
                stats.orderedSiteCount++;
                stats.classificationOrders[siteTag(site.get("site_tag"))] += order.totalOrders;
                for (String category : siteCategories(site.get("cat_names"))) {
                    stats.categoryOrders.merge(category, order.totalOrders, Long::sum);
                }
                mergeCounts(stats.countryOrders, order.countryOrders);
            }
        }
        List<Map<String, Object>> monthly = new ArrayList<>();
        for (MonthlyStats stats : monthlyStats.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("site_month", stats.month);
            item.put("user_group", stats.group);
            item.put("admin_name", stats.adminName);
            item.put("real_name", stats.adminName);
            item.put("site_count", stats.siteCount);
            item.put("total_orders", stats.totalOrders);
            item.put("deduplicated_orders", stats.totalOrders);
            item.put("valid_deduplicated_orders", stats.validOrders);
            item.put("ordered_site_count", stats.orderedSiteCount);
            item.put("successful_orders", stats.successfulOrders);
            item.put("successful_amount", money(stats.successfulAmount));
            BigDecimal recoveredAmount = policy.recoveredAmount(stats.successfulAmount, stats.specialAmount, factor);
            item.put("recovered_successful_amount_rmb", money(recoveredAmount.multiply(exchangeRate)));
            item.put("order_conversion_rate", percent(stats.totalOrders, stats.siteCount));
            item.put("site_conversion_rate", percent(stats.orderedSiteCount, stats.siteCount));
            // Keep the old field for existing clients; it now means order conversion.
            item.put("conversion_rate", percent(stats.totalOrders, stats.siteCount));
            item.put("classification_breakdown", classificationBreakdown(
                    stats.classificationOrders[0], stats.classificationOrders[1], stats.classificationOrders[2]));
            item.put("category_breakdown", categoryBreakdown(stats.categoryOrders));
            item.put("customer_country_breakdown", countryBreakdown(stats.countryOrders));
            monthly.add(item);
        }
        if (!scope.administrator()) {
            monthly.forEach(row -> {
                if (!isOwnPerformanceAccount(text(row, "real_name"), scope.ownerName(), teacherMap)) {
                    SharedDataFields.retainPerformanceFields(row, scope);
                }
            });
        }
        sortByDeduplicatedOrders(monthly);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user_group", userGroup == null ? "ALL" : userGroup);
        result.put("start_date", effectiveStart);
        result.put("end_date", effectiveEnd);
        result.put("site_created_month", effectiveSiteCreatedMonth);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("exchange_rate", exchangeRate);
        parameters.put("rate_factor", factor);
        parameters.put("batch_site_commission_tiers", batchSiteCommissionTiers());
        parameters.put("commission_tiers", regularCommissionTiers());
        parameters.put("special_channel_success_rate", SpecialChannelImportService.SUCCESS_RATE);
        parameters.put("special_channel_order_amount", policy.orderAmount());
        parameters.put("special_channel_settlement_mode", policy.mode());
        parameters.put("special_channel_source", policy.source());
        if (scope.administrator()) parameters.put("special_channels", policy.specialChannels());
        parameters.put("excluded_user_groups", policy.excludedGroups());
        if (scope.administrator()) parameters.put("leader_commission_rate", LEADER_COMMISSION_RATE);
        result.put("parameters", parameters);
        result.put("total_member_commission_rmb", money(totalMemberCommission));
        result.put("personal_performance", personal);
        result.put("monthly_conversion", monthly);
        if (scope.administrator()) {
            result.put("total_leader_group_commission_rmb", money(totalLeaderGroupCommission));
            result.put("total_leader_commission_rmb", money(totalLeaderCommission));
            result.put("leader_summary", leaders);
            result.put("server_order_summary", summarizeServerOrders(userGroup, today));
        }
        return result;
    }

    private List<Map<String, Object>> summarizeServerOrders(String userGroup, LocalDate today) {
        YearMonth currentMonth = YearMonth.from(today);
        return revenueMapper.serverOrderStats(userGroup, currentMonth.minusMonths(2).atDay(1).toString(),
                currentMonth.minusMonths(1).atDay(1).toString(), currentMonth.atDay(1).toString(),
                today.plusDays(1).toString())
                .stream().map(row -> {
                    Map<String, Object> stats = new LinkedHashMap<>(row);
                    long sites = number(row.get("total_site")).longValue();
                    for (String period : List.of("total", "last_two_month", "last_month", "current_month")) {
                        String rate = "total".equals(period) ? "total_order_rate" : period + "_rate";
                        stats.put(rate, percent(number(row.get(period + "_order_count")).longValue(), sites));
                    }
                    return stats;
                }).toList();
    }

    static void sortByDeduplicatedOrders(List<Map<String, Object>> rows) {
        rows.sort(Comparator
                .comparing((Map<String, Object> row) -> number(row.get("deduplicated_orders")), Comparator.reverseOrder())
                .thenComparing(row -> text(row, "user_group"))
                .thenComparing(row -> text(row, "real_name")));
    }

    static void sortByValidDeduplicatedOrders(List<Map<String, Object>> rows) {
        rows.sort(Comparator
                .comparing((Map<String, Object> row) -> number(row.get("valid_deduplicated_orders")), Comparator.reverseOrder())
                .thenComparing(row -> number(row.get("deduplicated_orders")), Comparator.reverseOrder())
                .thenComparing(row -> text(row, "user_group"))
                .thenComparing(row -> text(row, "real_name")));
    }

    // A special-channel upload can use the same owner name in another group.
    // Keep its revenue separate so it cannot reassign that owner's existing sites.
    private record AccountKey(String adminName, String group) {}

    private Map<AccountKey, AccountStats> loadAccounts(String userGroup, String ownerName,
                                                    List<String> teacherSuffixes,
                                                    String startDate, String endDate, RevenueSettlementPolicy policy) {
        Map<AccountKey, AccountStats> accounts = new LinkedHashMap<>();
        for (Map<String, Object> row : revenueMapper.adminOrderStats(userGroup, ownerName, teacherSuffixes, startDate, endDate)) {
            AccountStats stats = accounts.computeIfAbsent(
                    new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                    key -> new AccountStats(key.adminName()));
            stats.group = text(row, "user_group");
            stats.totalOrders = number(row.get("total_orders")).longValue();
            stats.validOrders = number(row.get("valid_orders")).longValue();
            stats.regularValidOrders = number(row.get("regular_valid_orders")).longValue();
            stats.batchValidOrders = number(row.get("batch_valid_orders")).longValue();
            stats.successfulOrders = number(row.get("successful_orders")).longValue();
            stats.standaloneOrders = number(row.get("standalone_orders")).longValue();
            stats.batchOrders = number(row.get("batch_orders")).longValue();
            stats.copyOrders = number(row.get("copy_orders")).longValue();
            stats.originalAmount = number(row.get("original_amount"));
            stats.batchSiteAmount = number(row.get("batch_site_amount"));
        }
        for (Map<String, Object> row : revenueMapper.adminOrderCountryStats(
                userGroup, ownerName, teacherSuffixes, startDate, endDate)) {
            AccountStats stats = accounts.computeIfAbsent(
                    new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                    key -> new AccountStats(key.adminName()));
            stats.group = text(row, "user_group");
            stats.countryOrders.merge(countryName(row.get("customer_country")),
                    number(row.get("order_count")).longValue(), Long::sum);
        }
        for (Map<String, Object> row : revenueMapper.adminSiteStats(
                userGroup, ownerName, teacherSuffixes, startDate, endDate)) {
            AccountStats stats = accounts.computeIfAbsent(
                    new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                    key -> new AccountStats(key.adminName()));
            stats.group = text(row, "user_group");
            stats.siteCount = number(row.get("site_count")).longValue();
            stats.batchSiteCount = number(row.get("batch_site_count")).longValue();
            stats.validOrderedSiteCount = number(row.get("valid_ordered_site_count")).longValue();
        }
        for (Map<String, Object> row : revenueMapper.adminOrderCategoryStats(
                userGroup, ownerName, teacherSuffixes, startDate, endDate)) {
            AccountStats stats = accounts.computeIfAbsent(
                    new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                    key -> new AccountStats(key.adminName()));
            stats.group = text(row, "user_group");
            stats.categoryOrders.merge(categoryName(row.get("category_name")),
                    number(row.get("order_count")).longValue(), Long::sum);
            stats.categoryOrderedSites.merge(categoryName(row.get("category_name")),
                    number(row.get("ordered_site_count")).longValue(), Long::sum);
        }
        if (policy.automaticChannelPricingEnabled() && !policy.specialChannels().isEmpty()) {
            for (Map<String, Object> row : revenueMapper.adminChannelOrderStats(
                    userGroup, ownerName, teacherSuffixes, startDate, endDate, policy.specialChannels())) {
                AccountStats stats = accounts.computeIfAbsent(
                        new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                        key -> new AccountStats(key.adminName()));
                stats.group = text(row, "user_group");
                long count = number(row.get("special_orders")).longValue();
                BigDecimal fixed = policy.specialAmount(count);
                stats.specialOrders += count;
                stats.channelSpecialAmount = fixed;
                stats.specialAmount = stats.specialAmount.add(fixed);
                stats.originalAmount = stats.originalAmount.subtract(number(row.get("paid_amount"))).add(fixed);
                stats.batchSiteAmount = stats.batchSiteAmount.subtract(number(row.get("batch_paid_amount")));
                stats.successfulOrders -= number(row.get("paid_orders")).longValue();
            }
        }
        if (!policy.automaticChannelPricingEnabled()) {
        for (Map<String, Object> row : revenueMapper.specialChannelStats(
                userGroup, ownerName, teacherSuffixes, startDate, endDate)) {
            AccountStats stats = accounts.computeIfAbsent(
                    new AccountKey(text(row, "admin_name"), text(row, "user_group")),
                    key -> new AccountStats(key.adminName()));
            stats.group = text(row, "user_group");
            long count = number(row.get("special_orders")).longValue();
            stats.specialOrders += count;
            BigDecimal amount = policy.specialAmount(count);
            stats.specialAmount = stats.specialAmount.add(amount);
            stats.originalAmount = stats.originalAmount.add(amount);
        }
        }
        return accounts;
    }

    private static List<String> teacherSuffixes(List<String> owners,
                                                Map<String, String> teacherMap) {
        return teacherMap.entrySet().stream()
                .filter(entry -> owners.contains(entry.getKey()))
                .map(Map.Entry::getValue)
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static boolean isTeacherSuffixAccount(String adminName, Map<String, String> teacherMap) {
        return teacherMap.values().stream()
                .anyMatch(value -> hasSuffix(adminName, value));
    }

    private static boolean isOwnPerformanceAccount(String adminName, String ownerName,
                                                   Map<String, String> teacherMap) {
        if (Objects.equals(adminName, ownerName)) return true;
        String ownTeacherSuffix = teacherMap.get(ownerName);
        return ownTeacherSuffix != null && hasSuffix(adminName, ownTeacherSuffix);
    }

    private static boolean hasSuffix(String accountName, String suffix) {
        String account = Objects.toString(accountName, "").trim().toLowerCase(Locale.ROOT);
        String normalizedSuffix = Objects.toString(suffix, "").trim().toLowerCase(Locale.ROOT);
        return !account.isEmpty() && !normalizedSuffix.isEmpty() && account.endsWith(normalizedSuffix);
    }

    /**
     * Uses the same successful-amount definition as personal performance:
     * the leader's canonical account plus paid amounts synchronized from
     * accounts matching the leader's mentor suffix. Those synced amounts are
     * still counted in the group commission base (see commissionBaseAmount),
     * so a leader who mentors interns earns group commission on them in
     * addition to the personal commission the mentor account receives.
     */
    private static BigDecimal personalSuccessfulAmount(String configuredLeaderName,
                                                        Collection<AccountStats> accounts,
                                                        Map<String, String> teacherMap) {
        return personalAmount(configuredLeaderName, accounts, teacherMap, false);
    }

    private static BigDecimal personalAmount(String configuredLeaderName, Collection<AccountStats> accounts,
                                             Map<String, String> teacherMap, boolean specialOnly) {
        String leaderName = configuredLeaderName;
        BigDecimal amount = accounts.stream()
                .filter(account -> leaderName.equals(account.adminName))
                .map(account -> specialOnly ? account.specialAmount : account.originalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // A leader who is also a mentor receives the paid amounts of their
        // interns (accounts with the configured mentor suffix) on the personal
        // side too. This keeps leader_personal_amount in sync with the mentor's
        // successful_amount shown in personal performance.
        for (AccountStats account : accounts) {
            for (Map.Entry<String, String> rule : teacherMap.entrySet()) {
                if (!hasSuffix(account.adminName, rule.getValue())) continue;
                if (leaderName.equals(rule.getKey())) {
                    amount = amount.add(specialOnly ? account.specialAmount : account.originalAmount);
                }
                break;
            }
        }
        return amount;
    }

    /** Regular tiers use the converted RMB commission base and are not progressive. */
    static BigDecimal regularCommissionRate(BigDecimal commissionBase) {
        if (commissionBase.compareTo(REGULAR_LOW_THRESHOLD) <= 0) return REGULAR_LOW_RATE;
        if (commissionBase.compareTo(REGULAR_MIDDLE_THRESHOLD) <= 0) return REGULAR_MIDDLE_RATE;
        return REGULAR_HIGH_RATE;
    }

    /** Batch-site tiers use the converted RMB commission base and are not progressive. */
    static BigDecimal batchSiteCommissionRate(BigDecimal commissionBase) {
        if (commissionBase.compareTo(BATCH_SITE_MIDDLE_THRESHOLD) < 0) {
            return BATCH_SITE_LOW_RATE;
        }
        if (commissionBase.compareTo(BATCH_SITE_HIGH_THRESHOLD) <= 0) {
            return BATCH_SITE_MIDDLE_RATE;
        }
        return BATCH_SITE_HIGH_RATE;
    }

    private static List<Map<String, Object>> batchSiteCommissionTiers() {
        return List.of(
                Map.of("min", 0, "max", 50000, "max_inclusive", false, "rate", BATCH_SITE_LOW_RATE),
                Map.of("min", 50000, "max", 150000, "max_inclusive", true, "rate", BATCH_SITE_MIDDLE_RATE),
                Map.of("min_exclusive", 150000, "rate", BATCH_SITE_HIGH_RATE)
        );
    }

    private static List<Map<String, Object>> regularCommissionTiers() {
        return List.of(
                Map.of("max", REGULAR_LOW_THRESHOLD, "rate", REGULAR_LOW_RATE),
                Map.of("min_exclusive", REGULAR_LOW_THRESHOLD, "max", REGULAR_MIDDLE_THRESHOLD, "rate", REGULAR_MIDDLE_RATE),
                Map.of("min_exclusive", REGULAR_MIDDLE_THRESHOLD, "rate", REGULAR_HIGH_RATE)
        );
    }

    static List<Map<String, Object>> classificationBreakdown(long standalone, long batch, long copy) {
        long total = standalone + batch + copy;
        return List.of(
                classificationItem(0, "单独建站", standalone, total),
                classificationItem(1, "批量建站", batch, total),
                classificationItem(2, "复制站", copy, total)
        );
    }

    static List<Map<String, Object>> categoryBreakdown(Map<String, Long> categories) {
        long total = categories.values().stream().filter(Objects::nonNull).mapToLong(Long::longValue).sum();
        return categories.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> Map.<String, Object>of(
                        "category", categoryName(entry.getKey()),
                        "order_count", entry.getValue(),
                        "ratio", percent(entry.getValue(), total)))
                .toList();
    }

    /** Multi-category orders contribute to each type, with one denominator for the reporting scope. */
    static List<Map<String, Object>> categoryOrderBreakdown(Map<String, Long> categories,
                                                               Map<String, Long> orderedSites,
                                                               long totalOrders) {
        return categories.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> Map.<String, Object>of(
                        "category", categoryName(entry.getKey()),
                        "order_count", entry.getValue(),
                        "ordered_site_count", orderedSites.getOrDefault(entry.getKey(), 0L),
                        "ratio", percent(entry.getValue(), totalOrders)))
                .toList();
    }

    static List<Map<String, Object>> countryBreakdown(Map<String, Long> countries) {
        long total = countries.values().stream().filter(Objects::nonNull).mapToLong(Long::longValue).sum();
        return countries.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> Map.<String, Object>of(
                        "country", countryName(entry.getKey()),
                        "order_count", entry.getValue(),
                        "ratio", percent(entry.getValue(), total)))
                .toList();
    }

    private static void mergeCounts(Map<String, Long> target, Map<String, Long> source) {
        source.forEach((key, value) -> target.merge(categoryName(key), value, Long::sum));
    }

    private List<String> siteCategories(Object value) {
        if (value instanceof Collection<?> collection) {
            List<String> result = collection.stream().map(RevenueSummaryService::categoryName).distinct().toList();
            return result.isEmpty() ? List.of("未分类") : result;
        }
        String raw = Objects.toString(value, "").trim();
        if (raw.isEmpty()) return List.of("未分类");
        try {
            List<Object> parsed = objectMapper.readValue(raw, new TypeReference<>() {});
            List<String> result = parsed.stream().map(RevenueSummaryService::categoryName).distinct().toList();
            return result.isEmpty() ? List.of("未分类") : result;
        } catch (Exception ignored) {
            return List.of(categoryName(raw));
        }
    }

    private static String categoryName(Object value) {
        String category = Objects.toString(value, "").trim();
        return category.isEmpty() ? "未分类" : category;
    }

    private static String countryName(Object value) {
        String country = Objects.toString(value, "").trim();
        return country.isEmpty() ? "未知" : country;
    }

    private static Map<String, Object> classificationItem(int type, String label, long orders, long total) {
        return Map.of("type", type, "label", label, "orders", orders, "ratio", percent(orders, total));
    }

    private static int siteTag(Object value) {
        int tag = number(value).intValue();
        return tag >= 0 && tag <= 2 ? tag : 0;
    }

    /** Maps an alias account name back to its primary name, or returns it unchanged. */
    private static String realName(String adminName, Map<String, List<String>> mergeMap) {
        if (adminName == null) return null;
        for (Map.Entry<String, List<String>> entry : mergeMap.entrySet()) {
            if (entry.getValue().contains(adminName)) return entry.getKey();
        }
        return adminName;
    }

    private static Map<String, List<String>> stringListMap(Object value) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (v instanceof Collection<?> collection) {
                    result.put(String.valueOf(k), collection.stream().map(String::valueOf).toList());
                }
            });
        }
        return result;
    }

    private static Map<String, String> stringMap(Object value) {
        Map<String, String> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) map.forEach((k, v) -> result.put(String.valueOf(k), String.valueOf(v)));
        return result;
    }

    private static Set<String> stringSet(Object value) {
        if (!(value instanceof Collection<?> collection)
                || collection.stream().anyMatch(item -> !(item instanceof String))) {
            throw new IllegalStateException("departedEmployees 必须是字符串数组");
        }
        Set<String> result = new LinkedHashSet<>();
        collection.forEach(item -> result.add(((String) item).trim()));
        return result;
    }

    private static String normalizeGroup(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value)) return null;
        String group = value.trim();
        if (group.length() > 32 || !group.matches("[\\p{L}\\p{N}_-]+")) {
            throw new IllegalArgumentException("userGroup must be an existing site group or empty");
        }
        return group;
    }

    private static String normalizeMonth(String value, LocalDate fallbackDate) {
        if (value != null && !value.isBlank()) {
            try {
                return YearMonth.parse(value.trim()).toString();
            } catch (RuntimeException ignored) {
                // Invalid manual input falls back to the current business month.
            }
        }
        return YearMonth.from(fallbackDate).toString();
    }

    private static String text(Map<String, Object> row, String key) { return Objects.toString(row.get(key), ""); }
    private static String domain(String value) {
        String result = Objects.toString(value, "").trim().toLowerCase(Locale.ROOT);
        int scheme = result.indexOf("://");
        if (scheme >= 0) result = result.substring(scheme + 3);
        int slash = result.indexOf('/');
        if (slash >= 0) result = result.substring(0, slash);
        int port = result.indexOf(':');
        if (port >= 0) result = result.substring(0, port);
        return result.startsWith("www.") ? result.substring(4) : result;
    }
    private static BigDecimal number(Object value) { return decimal(value, "0"); }
    private static BigDecimal decimal(Object value, String fallback) {
        try { return new BigDecimal(Objects.toString(value, fallback)); }
        catch (NumberFormatException ignored) { return new BigDecimal(fallback); }
    }
    private static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }
    private static BigDecimal percent(long numerator, long denominator) {
        return denominator == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(numerator)
                .multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
    }

    static BigDecimal hundredSiteConversionRate(long validOrders, long siteCount, long periodDays) {
        if (siteCount == 0 || periodDays <= 0) return BigDecimal.ZERO;
        return BigDecimal.valueOf(validOrders).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(siteCount).multiply(BigDecimal.valueOf(periodDays)),
                        2, RoundingMode.HALF_UP);
    }

    private static final class AccountStats {
        final String adminName;
        String group = "";
        long totalOrders;
        long validOrders;
        long regularValidOrders;
        long batchValidOrders;
        long successfulOrders;
        long specialOrders;
        long syncedSpecialOrders;
        BigDecimal specialAmount = BigDecimal.ZERO;
        long standaloneOrders;
        long batchOrders;
        long copyOrders;
        long siteCount;
        long batchSiteCount;
        long validOrderedSiteCount;
        final Map<String, Long> categoryOrders = new LinkedHashMap<>();
        final Map<String, Long> categoryOrderedSites = new LinkedHashMap<>();
        final Map<String, Long> countryOrders = new LinkedHashMap<>();
        BigDecimal channelSpecialAmount = BigDecimal.ZERO;
        BigDecimal originalAmount = BigDecimal.ZERO;
        BigDecimal batchSiteAmount = BigDecimal.ZERO;
        AccountStats(String adminName) { this.adminName = adminName; }
    }

    private static final class PersonStats {
        final String realName;
        final Set<String> groups = new TreeSet<>();
        final Set<String> accounts = new TreeSet<>();
        long totalOrders;
        long validOrders;
        long regularValidOrders;
        long batchValidOrders;
        long successfulOrders;
        long specialOrders;
        long syncedSpecialOrders;
        BigDecimal specialAmount = BigDecimal.ZERO;
        long standaloneOrders;
        long batchOrders;
        long copyOrders;
        long siteCount;
        long batchSiteCount;
        long validOrderedSiteCount;
        final Map<String, Long> categoryOrders = new LinkedHashMap<>();
        final Map<String, Long> categoryOrderedSites = new LinkedHashMap<>();
        final Map<String, Long> countryOrders = new LinkedHashMap<>();
        BigDecimal originalAmount = BigDecimal.ZERO;
        BigDecimal syncedAmount = BigDecimal.ZERO;
        BigDecimal syncedSpecialAmount = BigDecimal.ZERO;
        BigDecimal batchSiteAmount = BigDecimal.ZERO;
        BigDecimal syncedBatchSiteAmount = BigDecimal.ZERO;
        boolean commissionEligible;
        PersonStats(String realName) { this.realName = realName; }
    }

    private static final class MonthlyStats {
        final String group;
        final String month;
        final String adminName;
        long siteCount;
        long totalOrders;
        long validOrders;
        long orderedSiteCount;
        long successfulOrders;
        final long[] classificationOrders = new long[3];
        final Map<String, Long> categoryOrders = new LinkedHashMap<>();
        final Map<String, Long> countryOrders = new LinkedHashMap<>();
        BigDecimal successfulAmount = BigDecimal.ZERO;
        BigDecimal specialAmount = BigDecimal.ZERO;
        MonthlyStats(String group, String month, String adminName) {
            this.group = group;
            this.month = month;
            this.adminName = adminName;
        }
    }

    private static final class DomainOrderStats {
        long totalOrders;
        long validOrders;
        long successfulOrders;
        BigDecimal successfulAmount = BigDecimal.ZERO;
        BigDecimal specialAmount = BigDecimal.ZERO;
        final Map<String, Long> countryOrders = new LinkedHashMap<>();
    }
}
