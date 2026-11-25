package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class WowPricesTest {

  @Test
  void quotedCsvFields() {
    assertEquals(List.of("3042", "BKP \"Sparrow\" Smallbore", "4675"),
        WowPrices.fields("3042,\"BKP \"\"Sparrow\"\" Smallbore\",4675"));
    assertEquals(List.of("3899", "Legends of the Gurubashi, Volume 3", "0"),
        WowPrices.fields("3899,\"Legends of the Gurubashi, Volume 3\",0"));
  }

  @Test
  void goldFormat() {
    assertEquals("29c", WowPrices.gold(29));
    assertEquals("24s 33c", WowPrices.gold(2433));
    assertEquals("12g 99s", WowPrices.gold(129900));
    assertEquals("1,234g 05s", WowPrices.gold(12_340_500));
    assertEquals("-", WowPrices.gold(-1));
  }

  @Test
  void updatedInEasternTime() {
    final var now = ZonedDateTime.parse("2026-11-25T12:00:00-05:00[America/New_York]");
    assertEquals("updated 8:26 AM EST today", WowPrices.updatedEst(Instant.parse("2026-11-25T13:26:06Z"), now));
    assertEquals("updated 11:30 PM EST yesterday", WowPrices.updatedEst(Instant.parse("2026-11-25T04:30:00Z"), now));
    assertEquals("update time unknown", WowPrices.updatedEst(null, now));
  }

  private static JsonObject auc(final int item, final int qty, final long unit) {
    return JsonParser.parseString("{\"item\":{\"id\":" + item + "},\"quantity\":" + qty
        + ",\"unit_price\":" + unit + "}").getAsJsonObject();
  }

  @Test
  void liveTiersGroupAndSort() {
    WowPrices.build(List.of(auc(12363, 5, 253100), auc(12363, 1, 129900), auc(12363, 4, 129900),
        auc(12363, 3, 130000),
        JsonParser.parseString("{\"item\":{\"id\":12360},\"quantity\":1,\"buyout\":350000}").getAsJsonObject()));
    final var p = WowPrices.byId(12363);
    assertEquals(129900, p.lowest());
    assertEquals(13, p.listed());
    assertEquals(4, p.auctions());
    assertEquals(new WowPrices.Tier(129900, 5), p.tiers().get(0));
    assertEquals(350000, WowPrices.byId(12360).lowest(), "buyout-only listing counts");
    assertEquals("12g 99s  x5\n13g 00s  x3\n25g 31s  x5", WowPrices.tierLines(p.tiers(), 8));
    assertTrue(WowPrices.tierLines(p.tiers(), 2).endsWith("+5 more up to 25g 31s"));
  }

  @Test
  void tsmMergeKeepsAveragesAndNames() {
    final var realm = WowPrices.parse("itemId,name,marketValue,minBuyout,recent,historical,updatedAt\n"
        + "12363,Arcane Crystal,121197,129900,132249,120000,2026-11-25T09:26:07Z\n");
    final var region = WowPrices.parse("itemId,name,marketValue,historical,avgSalePrice,saleRate,soldPerDay,updatedAt\n"
        + "12363,Arcane Crystal,137114,1,119500,0.685,71.24,x\n");
    final var m = WowPrices.mergeTsm(realm, region);
    assertEquals(119500, m.get(12363).regionAvgSale());
    assertEquals(121197, m.get(12363).market());
    assertEquals("~71/day", WowPrices.perDay(m.get(12363).soldPerDay()));
    assertEquals("~0.6/day", WowPrices.perDay(0.646));
  }

  @Test
  void bigGoldIsQuotedInCsv() {
    assertEquals("\"1,980g 00s\"", WowPrices.csv(WowPrices.gold(19_800_000)));
    assertEquals(List.of("12717", "1,980g 00s", "2"), WowPrices.fields("12717," + WowPrices.csv(WowPrices.gold(19_800_000)) + ",2"));
  }
}
