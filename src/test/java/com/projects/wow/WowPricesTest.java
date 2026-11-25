package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    assertEquals("1s 13c", WowPrices.gold(113));
    assertEquals("89g 99s 81c", WowPrices.gold(899981));
    assertEquals("1,234g 0s 0c", WowPrices.gold(12_340_000));
    assertEquals("-", WowPrices.gold(-1));
  }

  @Test
  void updatedInEasternTime() {
    final var now = ZonedDateTime.parse("2026-11-25T12:00:00-05:00[America/New_York]");
    assertEquals("updated 4:26 AM EST today", WowPrices.updatedEst("2026-11-25T09:26:07Z", now));
    assertEquals("updated 11:30 PM EST yesterday", WowPrices.updatedEst("2026-11-25T04:30:00Z", now));
    assertEquals("update time unknown", WowPrices.updatedEst("", now));
  }

  @Test
  void mergeJoinsRealmAndRegion() {
    final var realm = WowPrices.parse("itemId,name,marketValue,minBuyout,recent,historical,updatedAt\n"
        + "2589,Linen Cloth,29,25,27,27,2026-11-25T09:26:07Z\n");
    final var region = WowPrices.parse("itemId,name,marketValue,historical,avgSalePrice,saleRate,soldPerDay,updatedAt\n"
        + "2589,Linen Cloth,31,30,28,0.5,120.5,2026-11-25T08:58:25Z\n"
        + "873,Staff of Jordan,899981,1024903,669348,0.339,1.865,2026-11-24T08:58:25Z\n");
    final var m = WowPrices.merge(realm, region);
    assertEquals(25, m.get(2589).minBuyout());
    assertEquals(28, m.get(2589).regionAvgSale());
    assertEquals(120.5, m.get(2589).soldPerDay());
    assertEquals(-1, m.get(873).market(), "region-only item has no AH numbers");
    assertEquals(669348, m.get(873).regionAvgSale());
  }
}
