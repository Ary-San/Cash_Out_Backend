package com.checkout.backend.ai.assistant;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.market.MarketDataUnavailableException;
import com.checkout.backend.investment_portfolio.asset.dto.AssetResponse;
import com.checkout.backend.investment_portfolio.asset.history.dto.AssetPriceResponse;
import com.checkout.backend.investment_portfolio.asset.model.Asset;
import com.checkout.backend.investment_portfolio.asset.model.AssetType;
import com.checkout.backend.investment_portfolio.asset.quote.dto.AssetQuoteResponse;
import com.checkout.backend.investment_portfolio.asset.repository.AssetRepository;
import com.checkout.backend.investment_portfolio.asset.service.AssetService;
import com.checkout.backend.investment_portfolio.trade_order.dto.TradeOrderResponse;
import com.checkout.backend.investment_portfolio.trade_order.model.OrderSide;
import com.checkout.backend.investment_portfolio.trade_order.model.OrderStatus;
import com.checkout.backend.investment_portfolio.trade_order.service.TradeOrderService;
import com.checkout.backend.investment_portfolio.watchlist.service.WatchlistService;
import com.checkout.backend.news.dto.NewsResponses.NewsAssetResponse;
import com.checkout.backend.news.dto.NewsResponses.NewsItemResponse;
import com.checkout.backend.news.dto.NewsResponses.NewsPageResponse;
import com.checkout.backend.news.service.NewsService;
import com.checkout.backend.user.model.User;
import com.checkout.backend.web.PageResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Las herramientas de mercado del asistente, con los servicios simulados: que resuelven, recortan y nunca inventan. */
class MarketToolsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 26);

    private final AssetRepository assets = mock(AssetRepository.class);
    private final AssetService assetService = mock(AssetService.class);
    private final WatchlistService watchlist = mock(WatchlistService.class);
    private final TradeOrderService orders = mock(TradeOrderService.class);
    private final NewsService news = mock(NewsService.class);
    private final MarketTools tools = new MarketTools(assets, assetService, watchlist, orders, news,
            Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    private final JsonMapper json = JsonMapper.builder().build();
    private final User user = new User();

    private static AssetResponse response(long id, String symbol, String name) {
        return AssetResponse.builder().id(id).symbol(symbol).name(name).type(AssetType.STOCK).currency("USD").active(true).build();
    }

    private void catalog(long id, String symbol, String name) {
        Asset asset = Asset.builder().id(id).symbol(symbol).name(name).active(true).build();
        // Como el repositorio de verdad, sin distinguir mayusculas.
        when(assets.findBySymbolIgnoreCase(argThat(s -> s != null && s.equalsIgnoreCase(symbol)))).thenReturn(Optional.of(asset));
        when(assetService.get(id)).thenReturn(response(id, symbol, name));
    }

    /** Cierres diarios desde 'days' dias atras, subiendo de a 1 desde 'start'. */
    private void closes(long id, int days, double start) {
        List<AssetPriceResponse> list = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            list.add(new AssetPriceResponse(TODAY.minusDays(days - 1 - i), BigDecimal.valueOf(start + i)));
        }
        when(assetService.priceHistory(eq(id), any(), any())).thenReturn(list);
    }

    private JsonNode run(String name, Map<String, Object> input) {
        return json.readTree(tools.run(user, name, input));
    }

    @BeforeEach
    void emptyByDefault() {
        when(assets.findBySymbolIgnoreCase(any())).thenReturn(Optional.empty());
        when(assetService.searchActive(any(), isNull(), isNull(), any())).thenReturn(new PageResponse<>(List.of(), 0, 6, 0, 0));
    }

    @Test
    @DisplayName("get_asset: por simbolo trae el precio con su hora; por nombre resuelve al unico o devuelve candidatos")
    void asset() {
        catalog(1, "AAPL", "Apple Inc.");
        when(assetService.getQuote(1L)).thenReturn(AssetQuoteResponse.builder().symbol("AAPL").price(new BigDecimal("235.10"))
                .previousClose(new BigDecimal("230.00")).changePercent(new BigDecimal("2.22")).currency("USD")
                .updatedAt(LocalDateTime.of(2026, 11, 26, 15, 30)).build());

        JsonNode aapl = run("get_asset", Map.of("symbol", "AAPL"));
        assertThat(aapl.get("price").decimalValue()).isEqualByComparingTo("235.10");
        assertThat(aapl.get("priceUpdatedAt").asString()).startsWith("2026-11-26T15:30");

        when(assetService.searchActive(eq("apple"), isNull(), isNull(), any())).thenReturn(new PageResponse<>(
                List.of(response(1, "AAPL", "Apple Inc."), response(9, "APLE", "Apple Hospitality REIT")), 0, 6, 2, 1));
        // "Apple Inc." y "Apple Hospitality" empiezan igual: es ambiguo y Claude recibe los candidatos.
        JsonNode ambiguous = run("get_asset", Map.of("symbol", "apple"));
        assertThat(ambiguous.get("candidates").toString()).contains("AAPL (Apple Inc.)").contains("APLE");

        when(assetService.searchActive(eq("nvidia"), isNull(), isNull(), any())).thenReturn(new PageResponse<>(
                List.of(response(2, "NVDA", "NVIDIA Corp")), 0, 6, 1, 1));
        when(assetService.getQuote(2L)).thenThrow(new InvalidRequestException("sin cotizacion"));
        JsonNode nvda = run("get_asset", Map.of("symbol", "nvidia"));
        assertThat(nvda.get("symbol").asString()).isEqualTo("NVDA");
        assertThat(nvda.get("price").asString()).isEqualTo("sin cotizacion todavia");

        assertThatThrownBy(() -> run("get_asset", Map.of("symbol", "ZZZZ"))).hasMessageContaining("No hay ningun activo");
    }

    @Test
    @DisplayName("get_price_history: resume el rango y reparte los puntos con el primero y el ultimo")
    void history() {
        catalog(1, "AAPL", "Apple Inc.");
        closes(1, 250, 100);
        JsonNode result = run("get_price_history", Map.of("symbol", "AAPL", "range", "1y"));
        assertThat(result.get("range").asString()).isEqualTo("1Y");
        assertThat(result.get("points")).hasSize(MarketTools.MAX_POINTS);
        assertThat(result.get("points").get(0).get("close").decimalValue()).isEqualByComparingTo("100");
        assertThat(result.get("points").get(MarketTools.MAX_POINTS - 1).get("date").asString()).isEqualTo("2026-11-26");
        assertThat(result.get("changePercent").decimalValue()).isEqualByComparingTo("249.00");
        assertThat(result.get("max").get("close").decimalValue()).isEqualByComparingTo("349");

        assertThatThrownBy(() -> run("get_price_history", Map.of("symbol", "AAPL", "range", "2W"))).hasMessageContaining("range");
    }

    @Test
    @DisplayName("compare_assets: filas en base 100 listas para graficar, sin repetir un activo")
    void compare() {
        catalog(1, "AAPL", "Apple Inc.");
        catalog(2, "NVDA", "NVIDIA Corp");
        closes(1, 30, 200);
        closes(2, 30, 50);
        JsonNode result = run("compare_assets", Map.of("symbols", List.of("AAPL", "NVDA", "aapl"), "range", "1M"));
        JsonNode rows = result.get("rows");
        assertThat(rows).hasSize(60);
        assertThat(rows.get(0).get("value").decimalValue()).isEqualByComparingTo("100");
        // NVDA sube de 50 a 79: 158 en base 100.
        assertThat(rows.get(59).get("symbol").asString()).isEqualTo("NVDA");
        assertThat(rows.get(59).get("value").decimalValue()).isEqualByComparingTo("158.00");
        assertThat(result.get("assets")).hasSize(2);

        assertThatThrownBy(() -> run("compare_assets", Map.of("symbols", List.of("AAPL")))).hasMessageContaining("2 a 5");
    }

    @Test
    @DisplayName("get_orders: las del usuario, filtradas por activo y con el motivo si se rechazaron")
    void orders() {
        catalog(1, "AAPL", "Apple Inc.");
        TradeOrderResponse buy = TradeOrderResponse.builder().symbol("AAPL").side(OrderSide.BUY).quantity(BigDecimal.ONE)
                .status(OrderStatus.EXECUTED).executionPrice(new BigDecimal("230")).tokensMoved(new BigDecimal("860"))
                .createdAt(LocalDateTime.of(2026, 11, 20, 10, 0)).build();
        TradeOrderResponse other = TradeOrderResponse.builder().symbol("TSLA").side(OrderSide.BUY).quantity(BigDecimal.ONE)
                .status(OrderStatus.REJECTED).rejectionReason("Fichas insuficientes").createdAt(LocalDateTime.of(2026, 11, 21, 9, 0)).build();
        when(orders.list(any(), any())).thenReturn(new PageResponse<>(List.of(other, buy), 0, 100, 2, 1));

        JsonNode onlyApple = run("get_orders", Map.of("symbol", "AAPL"));
        assertThat(onlyApple).hasSize(1);
        assertThat(onlyApple.get(0).get("date").asString()).isEqualTo("2026-11-20 10:00");
        JsonNode all = run("get_orders", Map.of());
        assertThat(all.get(0).get("rejectionReason").asString()).isEqualTo("Fichas insuficientes");
    }

    @Test
    @DisplayName("get_news: recorta el resumen, marca la variacion de cada activo y si Alpaca falla lo dice")
    void news() {
        String longSummary = "x".repeat(500);
        when(news.feed(any(), eq("market"), isNull(), isNull())).thenReturn(new NewsPageResponse(List.of(new NewsItemResponse(1,
                "Apple sube tras sus resultados", longSummary, "Benzinga", null, "https://x", null,
                Instant.parse("2026-11-26T12:00:00Z"), null, List.of(new NewsAssetResponse(1, "AAPL", "Apple", new BigDecimal("2.2"))))), null));
        JsonNode items = run("get_news", Map.of());
        assertThat(items.get(0).get("summary").asString()).hasSize(280).endsWith("…");
        assertThat(items.get(0).get("assets").get(0).asString()).isEqualTo("AAPL 2.20 %");

        when(news.feed(any(), eq("crypto"), isNull(), isNull())).thenThrow(new MarketDataUnavailableException("Alpaca no responde"));
        assertThat(run("get_news", Map.of("scope", "crypto")).get("note").asString()).contains("no estan disponibles");
        assertThatThrownBy(() -> run("get_news", Map.of("scope", "todo"))).hasMessageContaining("scope");
    }

    @Test
    @DisplayName("Las definiciones salen siempre iguales y en el mismo orden: asi se cachea el prompt")
    void definitionsAreStable() {
        String first = tools.definitions().toString();
        assertThat(tools.definitions().toString()).isEqualTo(first);
        assertThat(tools.definitions().stream().map(tool -> tool.name()).toList())
                .containsExactly("get_asset", "get_price_history", "compare_assets", "get_orders", "get_watchlist", "get_news");
        assertThat(tools.handles("get_news")).isTrue();
        assertThat(tools.handles("get_overview")).isFalse();
        assertThat(MarketTools.sample(List.of(1, 2, 3), 10)).containsExactly(1, 2, 3);
    }

}
