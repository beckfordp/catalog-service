// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.CatalogStatusFilter

import cats.effect.IO
import munit.CatsEffectSuite
import purerest.metrics.Metrics

import scala.jdk.CollectionConverters._

class CatalogListCacheMeteredSuite extends CatsEffectSuite {

  test("counts list-page lookups as hits or misses and delegates set") {
    Metrics.test[IO]("catalog-cache").use { tm =>
      for {
        underlying <- CatalogListCache.inMemory[IO]
        cache <- CatalogListCache.metered[IO](underlying, tm.meter)
        miss <- cache.get(CatalogStatusFilter.All, 10, 0)
        generation = miss match {
          case CachedPage.Miss(g) => g
          case other              => fail(s"expected a miss, got $other")
        }
        _ <- cache.set(generation, CatalogStatusFilter.All, 10, 0, Nil, 0L)
        hit <- cache.get(CatalogStatusFilter.All, 10, 0)
        _ <- cache.get(CatalogStatusFilter.All, 10, 0)
        metrics <- tm.collectMetrics
      } yield {
        assertEquals(hit, CachedPage.Hit(Nil, 0L))
        val points = metrics
          .find(_.getName == "catalog.cache.requests")
          .get
          .getLongSumData
          .getPoints
          .asScala
          .map(p =>
            p.getAttributes.asMap.asScala.values.head.toString -> p.getValue
          )
          .toMap
        assertEquals(points, Map("hit" -> 2L, "miss" -> 1L))
      }
    }
  }
}
