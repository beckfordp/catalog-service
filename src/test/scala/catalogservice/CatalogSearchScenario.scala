// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.CatalogFixtures.{assumeCreated, details}
import catalogservice.domain.{CatalogSearch, CatalogStatus, CatalogStatusFilter}
import cats.effect.IO
import munit.Assertions

import scala.concurrent.duration._

/** gluon ADM-18: one search scenario run against every `CatalogStore`. */
object CatalogSearchScenario extends Assertions {

  private def q(term: String): Option[CatalogSearch] =
    CatalogSearch.from(Some(term)).toOption.flatten

  def run(store: CatalogStore[IO]): IO[Unit] = {
    val all = CatalogStatusFilter.All
    val active = CatalogStatusFilter.Only(CatalogStatus.Active)
    def create(name: String, sku: String) =
      store.create(details(name, "", 1), sku).assumeCreated <* IO.sleep(
        2.millis
      )
    def skus(
        filter: CatalogStatusFilter,
        term: String,
        limit: Int = 20,
        offset: Int = 0
    ) =
      store.list(filter, limit, offset, q(term)).map { case (c, t) =>
        (c.map(_.sku), t)
      }
    for {
      _ <- create("Rolex Submariner", "watch-rolex-submariner")
      omega <- create("Omega Seamaster", "watch-omega-seamaster")
      _ <- create("Tudor Black Bay", "watch-tudor-bb")
      _ <- create("Sale 50% off", "promo-50")
      _ <- create("Sale 500", "promo-500")
      _ <- create("Promo one", "promo_1")
      _ <- create("Promo x", "promoX1")
      _ <- store.update(
        omega.id,
        details("Omega Seamaster", "", 1),
        Some(CatalogStatus.Retired)
      )
      byName <- skus(all, "SUBMAR")
      bySku <- skus(all, "TUDOR-B")
      watchesActive <- skus(active, "watch")
      watchesAll <- skus(all, "watch")
      secondPage <- skus(active, "watch", limit = 1, offset = 1)
      percent <- skus(all, "50%")
      underscore <- skus(all, "o_1")
      none <- skus(all, "zzz")
      unsearched <- store.list(all, 20, 0).map(_._2)
    } yield {
      assertEquals(byName, (List("watch-rolex-submariner"), 1L))
      assertEquals(bySku, (List("watch-tudor-bb"), 1L))
      assertEquals(
        watchesActive,
        (List("watch-tudor-bb", "watch-rolex-submariner"), 2L)
      )
      assertEquals(watchesAll._2, 3L)
      assertEquals(secondPage, (List("watch-rolex-submariner"), 2L))
      assertEquals(percent, (List("promo-50"), 1L))
      assertEquals(underscore, (List("promo_1"), 1L))
      assertEquals(none, (Nil, 0L))
      assertEquals(unsearched, 7L)
    }
  }
}
