package com.cyberflow.admin.crawler.health;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;

/** The analyzer only reads the response captured by the health probe. */
@Component
class SiteQualityAnalyzer {
    private static final Pattern PLACEHOLDER = Pattern.compile("^(coming soon|under construction|maintenance(?: mode)?|site is being updated)[.!]?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DEFAULT_PAGE = Pattern.compile("^(welcome to nginx[!.]?|apache2 (?:ubuntu|debian) default page|iis windows server)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HIDDEN_STYLE = Pattern.compile("(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden)\\b", Pattern.CASE_INSENSITIVE);
    private static final Set<String> DIRECTIVES_WITH_VALUES = Set.of("max-snippet", "max-image-preview", "max-video-preview", "unavailable_after");
    private static final int TITLE_HINT_LENGTH = 120;
    private static final int MAX_SCHEMA_NODES = 100;
    private static final int MAX_JSON_LD_LENGTH = 64 * 1024;
    private final ObjectMapper json;

    SiteQualityAnalyzer(ObjectMapper json) {
        this.json = json;
    }

    Finding analyze(String domain, boolean indexRequested, String approvedAlias, Homepage home, String healthReason) {
        if (home == null) {
            return Finding.skipped(healthReason.contains("超时") ? "REQUEST_TIMEOUT" : "NO_RESPONSE");
        }
        if (healthReason.contains("验证") || "challenge".equalsIgnoreCase(home.headers().firstValue("cf-mitigated").orElse(""))) {
            return Finding.skipped("CHALLENGE");
        }
        if (home.status() == 429) return Finding.skipped("RATE_LIMITED");
        if (home.status() == 401 || home.status() == 403) return Finding.skipped("ACCESS_RESTRICTED");
        if (home.status() == 206) return Finding.skipped("PARTIAL_RESPONSE");
        if (home.status() < 200 || home.status() >= 300) return Finding.skipped("HTTP_STATUS");

        String finalHost = host(home.uri().getHost());
        Issue redirect = host(domain).equals(finalHost) ? null : issue("Q-013", Severity.HINT,
                "请确认跳转目标是否为已批准的站点别名。", true, Map.of("finalHost", finalHost));
        if (redirect != null && !finalHost.equals(approvedAlias)) {
            return Finding.skipped("CROSS_DOMAIN_REDIRECT", redirect);
        }
        String encoding = home.headers().firstValue("content-encoding").orElse("identity");
        if (!"identity".equalsIgnoreCase(encoding)) return Finding.skipped("CONTENT_ENCODING");
        if (home.bytes() > MAX_HTML_BYTES) return Finding.skipped("HTML_TOO_LARGE");
        if (home.html().isBlank()) return Finding.skipped("EMPTY_RESPONSE");
        String type = home.headers().firstValue("content-type").orElse("").split(";", 2)[0].trim();
        if (!type.equalsIgnoreCase("text/html") && !type.equalsIgnoreCase("application/xhtml+xml")) {
            return Finding.skipped("NON_HTML");
        }

        Document document = Parser.htmlParser().parseInput(interruptible(home.html()), home.uri().toString());
        checkInterrupted();
        Element head = document.head();
        Element body = document.body();
        List<Issue> issues = new ArrayList<>();
        List<String> titles = textValues(head.select("title").eachText());
        String title = titles.isEmpty() ? "" : titles.get(0);
        boolean storeLayout = body.selectFirst(".woocommerce, .woocommerce-page, .products, .wc-block-grid, [class^=wc-block-]") != null;
        boolean placeholder = PLACEHOLDER.matcher(title).matches();
        List<String> headings = textValues(body.select("h1,h2,main p").eachText());
        if (!storeLayout && placeholder && headings.stream().anyMatch(value -> PLACEHOLDER.matcher(value).matches())) {
            issues.add(issue("Q-009", Severity.CRITICAL, "请检查首页是否仍显示占位或维护页面。", false,
                    Map.of("title", title, "template", "maintenance")));
        }
        if (!storeLayout && DEFAULT_PAGE.matcher(title).matches() && headings.stream().anyMatch(value ->
                DEFAULT_PAGE.matcher(value).matches() || value.toLowerCase(Locale.ROOT).contains("successfully installed"))) {
            issues.add(issue("Q-010", Severity.CRITICAL, "请确认域名已绑定到正确商城首页。", false,
                    Map.of("title", title, "template", "default-hosting")));
        }
        if (!issues.isEmpty()) {
            if (redirect != null) issues.add(redirect);
            return Finding.success(new Analysis("ANALYZED", null, issues));
        }
        if (healthReason.contains("响应内容过短")) return Finding.skipped("BODY_TOO_SHORT");
        if (Set.of("error establishing a database connection", "站点发生了关键错误", "there has been a critical error",
                "internal server error", "published_database_error").contains(healthReason)) {
            return Finding.success(new Analysis("REVIEW", "HTTP_200_ERROR_PAGE", List.of()));
        }
        if (redirect != null) issues.add(redirect);
        readRobots(document, home, indexRequested, issues);
        boolean renderShell = !storeLayout && body.selectFirst("#root, #app, #__next, [data-reactroot]") != null
                && body.text().length() < 200;
        if (titles.isEmpty() && !renderShell) issues.add(issue("Q-002", Severity.IMPROVE, "请为首页设置可在初始 HTML 中读取的标题。", false, Map.of("title", "")));
        if (titles.size() > 1) issues.add(issue("Q-003", Severity.IMPROVE, "请保留一个能代表首页的标题。", false, twoValues(titles)));
        if (titles.size() == 1 && title.codePointCount(0, title.length()) > TITLE_HINT_LENGTH) {
            issues.add(issue("Q-015", Severity.HINT, "请检查标题是否重复拼接了站点名、关键词或描述，并保留能准确概括首页的文字。",
                    false, Map.of("title", title, "titleLength", Integer.toString(title.codePointCount(0, title.length())))));
        }
        List<String> descriptions = textValues(head.select("meta[name=description]").eachAttr("content"));
        if (descriptions.isEmpty() && !renderShell) issues.add(issue("Q-004", Severity.IMPROVE, "可补充一段准确说明商城内容的首页描述。", false, Map.of("description", "")));
        if (descriptions.size() > 1) issues.add(issue("Q-005", Severity.IMPROVE, "请检查主题和 SEO 插件是否同时输出描述。", false, twoValues(descriptions)));
        URI foreignCanonical = readCanonical(head, finalHost, issues);
        readIdentity(document, finalHost, foreignCanonical, issues);
        checkInterrupted();
        body.select("script, style, template, [hidden], [aria-hidden=true]").remove();
        body.select("[style]").stream().filter(node -> HIDDEN_STYLE.matcher(node.attr("style")).find()).forEach(Element::remove);
        if (textValues(body.select("h1").eachText()).isEmpty()) {
            issues.add(issue("Q-011", Severity.HINT, "可检查首页是否有清楚的主标题。", false, Map.of("visibleH1", "0")));
        }
        body.select("nav, footer, [role=navigation], [role=contentinfo]").remove();
        Element main = body.selectFirst("main, [role=main]");
        if (main != null) {
            String text = main.text();
            int length = text.codePointCount(0, text.length());
            if (length < 80) issues.add(issue("Q-012", Severity.HINT, "可检查首页是否需要文字形式的店铺信息。", false,
                    Map.of("textLength", Integer.toString(length), "excerpt", text)));
        }
        if (renderShell) return Finding.success(new Analysis("REVIEW", "CLIENT_RENDERED", issues));
        if (placeholder && !storeLayout) return Finding.success(new Analysis("REVIEW", "POSSIBLE_PLACEHOLDER", issues));
        return Finding.success(new Analysis("ANALYZED", null, issues));
    }

    private static void readRobots(Document document, Homepage home, boolean indexRequested, List<Issue> issues) {
        Map<String, String> evidence = new LinkedHashMap<>();
        for (Element tag : document.select("meta[name=robots], meta[name=googlebot]")) {
            if (noindex(tag.attr("content"))) evidence.putIfAbsent("meta " + tag.attr("name").toLowerCase(Locale.ROOT), tag.attr("content"));
        }
        for (String value : home.headers().allValues("x-robots-tag")) {
            String agent = "";
            for (String part : value.toLowerCase(Locale.ROOT).split(",")) {
                String directive = part.strip();
                int colon = directive.indexOf(':');
                if (colon >= 0) {
                    String prefix = directive.substring(0, colon).strip();
                    if (DIRECTIVES_WITH_VALUES.contains(prefix)) continue;
                    agent = prefix;
                    directive = directive.substring(colon + 1).strip();
                }
                if ((agent.isEmpty() || agent.equals("googlebot")) && noindex(directive)) {
                    evidence.putIfAbsent("X-Robots-Tag", value);
                }
            }
        }
        if (!evidence.isEmpty()) issues.add(issue("Q-001", Severity.CRITICAL, "请确认上线首页是否需要移除阻止索引的指令。",
                !indexRequested, evidence));
    }

    private static URI readCanonical(Element head, String finalHost, List<Issue> issues) {
        Map<URI, String> values = new LinkedHashMap<>();
        String invalid = null;
        for (Element link : head.select("link[rel]")) {
            if (!List.of(link.attr("rel").toLowerCase(Locale.ROOT).split("\\s+")).contains("canonical")) continue;
            try {
                if (link.attr("href").isBlank()) throw new IllegalArgumentException();
                URI uri = URI.create(link.absUrl("href")).normalize();
                String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
                if (!Set.of("http", "https").contains(scheme) || uri.getHost() == null || uri.getUserInfo() != null) throw new IllegalArgumentException();
                int port = uri.getPort();
                if ((scheme.equals("http") && port == 80) || (scheme.equals("https") && port == 443)) port = -1;
                String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
                String authority = uri.getHost().toLowerCase(Locale.ROOT) + (port < 0 ? "" : ":" + port);
                URI normalized = new URI(scheme + "://" + authority + path + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
                values.putIfAbsent(normalized, scheme + "://" + authority + path);
            } catch (URISyntaxException | IllegalArgumentException | NullPointerException e) {
                if (invalid == null) invalid = link.attr("href").split("[?#]", 2)[0].replaceFirst("//[^/@]+@", "//");
            }
        }
        if (invalid != null) issues.add(issue("Q-006", Severity.IMPROVE, "请将首页 canonical 改为有效的 HTTP(S) URL。", false,
                Map.of("canonical", invalid, "reason", "无有效 HTTP(S) 地址")));
        if (values.size() > 1) {
            issues.add(issue("Q-007", Severity.IMPROVE, "请统一主题和插件给出的首页规范 URL。", false, twoValues(new ArrayList<>(values.values()))));
        } else if (values.size() == 1) {
            URI uri = values.keySet().iterator().next();
            if (!host(uri.getHost()).equals(finalHost)) return uri;
        }
        return null;
    }

    private void readIdentity(Document document, String finalHost, URI canonical, List<Issue> issues) {
        Set<IdentitySignal> signals = new LinkedHashSet<>();
        for (Element tag : document.head().select("meta[property=og:url], meta[name=og:url]")) {
            addIdentity(signals, "openGraphUrl", tag.attr("content"), finalHost);
        }
        List<JsonNode> nodes = new ArrayList<>();
        for (Element script : document.select("script[type=application/ld+json]")) {
            checkInterrupted();
            if (nodes.size() >= MAX_SCHEMA_NODES) break;
            String data = script.data();
            if (data.length() > MAX_JSON_LD_LENGTH) continue;
            try { collectGraph(json.readTree(data), nodes, 0); }
            catch (JsonProcessingException ignored) { /* Other scripts and HTML signals may still be valid. */ }
        }
        Set<String> publishers = new LinkedHashSet<>();
        for (JsonNode node : nodes) {
            if (schemaType(node.path("@type"), "WebSite")) {
                addIdentity(signals, "websiteUrl", node.path("url").asText(""), finalHost);
                addIdentity(signals, "websiteId", node.path("@id").asText(""), finalHost);
                String publisher = reference(node.path("publisher"));
                if (!publisher.isBlank()) publishers.add(publisher);
            }
            if (schemaType(node.path("@type"), "BreadcrumbList")) {
                JsonNode first = node.path("itemListElement").path(0);
                JsonNode item = first.path("item");
                String name = first.path("name").asText(item.path("name").asText(""));
                if ("home".equalsIgnoreCase(name.strip()) || "首页".equals(name.strip())) {
                    addIdentity(signals, "breadcrumbHome", reference(item), finalHost);
                }
            }
        }
        for (JsonNode node : nodes) {
            String id = node.path("@id").asText("");
            if (schemaType(node.path("@type"), "Organization") && publishers.contains(id)) {
                addIdentity(signals, "organizationUrl", node.path("url").asText(""), finalHost);
                addIdentity(signals, "organizationId", id, finalHost);
            }
        }

        String canonicalHost = canonical == null ? null : host(canonical.getHost());
        Map<String, String> canonicalEvidence = new LinkedHashMap<>();
        Map<String, String> identityEvidence = new LinkedHashMap<>();
        if (canonical != null) {
            canonicalEvidence.put("canonical", evidenceUrl(canonical));
            canonicalEvidence.put("finalHost", finalHost);
        }
        for (IdentitySignal signal : signals) {
            var evidence = host(signal.url().getHost()).equals(canonicalHost) ? canonicalEvidence : identityEvidence;
            evidence.merge(signal.field(), evidenceUrl(signal.url()), (first, next) -> first + " | " + next);
        }
        if (canonical != null) issues.add(issue("Q-008", Severity.IMPROVE,
                "请核对该目标是否为已批准的规范域名，并同步校对指向该域名的页面身份字段。", false, canonicalEvidence));
        if (!identityEvidence.isEmpty()) {
            identityEvidence.put("finalHost", finalHost);
            issues.add(issue("Q-014", Severity.IMPROVE, "请核对 Open Graph、Schema 网站身份及面包屑首页是否使用本站域名。",
                    false, identityEvidence));
        }
    }

    private static void collectGraph(JsonNode node, List<JsonNode> nodes, int depth) {
        if (node == null || depth > 8 || nodes.size() >= MAX_SCHEMA_NODES) return;
        if (node.isArray()) {
            for (JsonNode child : node) {
                if (nodes.size() >= MAX_SCHEMA_NODES) break;
                collectGraph(child, nodes, depth + 1);
            }
        } else if (node.isObject()) {
            nodes.add(node);
            collectGraph(node.get("@graph"), nodes, depth + 1);
        }
    }

    private static boolean schemaType(JsonNode node, String type) {
        if (node.isArray()) {
            for (JsonNode value : node) if (value.isTextual() && schemaType(value, type)) return true;
            return false;
        }
        String value = node.asText("");
        return value.equals(type) || value.equals("https://schema.org/" + type) || value.equals("http://schema.org/" + type);
    }

    private static String reference(JsonNode node) {
        if (node.isTextual()) return node.asText();
        return node.path("@id").asText(node.path("url").asText(""));
    }

    private static void addIdentity(Set<IdentitySignal> signals, String field, String value, String finalHost) {
        if (value.isBlank() || signals.size() >= 24) return;
        try {
            URI url = URI.create(value.strip());
            if (!("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()))
                    || url.getHost() == null || url.getUserInfo() != null || host(url.getHost()).equals(finalHost)) return;
            signals.add(new IdentitySignal(field, url));
        } catch (IllegalArgumentException ignored) { /* Invalid third-party markup is not a cross-domain signal. */ }
    }

    private static String evidenceUrl(URI uri) {
        String path = uri.getRawPath();
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority().toLowerCase(Locale.ROOT)
                + (path == null || path.isEmpty() ? "/" : path);
    }

    private record IdentitySignal(String field, URI url) {}

    private static boolean noindex(String value) {
        return List.of(value.toLowerCase(Locale.ROOT).split("[\\s,]+")).stream().anyMatch(Set.of("noindex", "none")::contains);
    }

    static String host(String value) {
        return value == null ? "" : IDN.toASCII(value).toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "").replaceFirst("\\.$", "");
    }

    private static List<String> textValues(Collection<String> values) {
        return values.stream().map(value -> value.strip().replaceAll("\\s+", " "))
                .filter(value -> !value.isBlank()).distinct().toList();
    }

    private static Map<String, String> twoValues(List<String> values) {
        return Map.of("first", values.get(0), "second", values.get(1), "count", Integer.toString(values.size()));
    }

    private static Issue issue(String code, Severity severity, String advice, boolean review, Map<String, String> evidence) {
        Map<String, String> bounded = new LinkedHashMap<>();
        evidence.forEach((key, value) -> bounded.put(key, value.substring(0,
                value.offsetByCodePoints(0, Math.min(200, value.codePointCount(0, value.length()))))));
        return new Issue(code, severity, advice, bounded, review);
    }

    private static Reader interruptible(String html) {
        return new StringReader(html) {
            @Override public int read(char[] buffer, int offset, int length) throws IOException {
                checkInterrupted();
                return super.read(buffer, offset, length);
            }
        };
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Quality parser interrupted");
    }
}
