// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.{CatalogStatus, CatalogStatusFilter}

import catalogservice.CatalogFixtures.{assumeCreated, details}
import cats.effect.IO
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.implicits._
import org.http4s.{Method, Request, Status}
import org.typelevel.ci.CIStringSyntax
import org.typelevel.log4cats.testing.StructuredTestingLogger
import org.typelevel.log4cats.testing.StructuredTestingLogger.WARN

/** A Redis failure must not fail `GET /catalogs`: Postgres is the source of
  * truth, the cache only an accelerator.
  */
class CatalogListCacheFallbackSuite extends CatsEffectSuite {

  private val boom = new RuntimeException("redis down")

  private def cache(
      failGet: Boolean,
      failSet: Boolean,
      failInvalidate: Boolean = false
  ): CatalogListCache[IO] =
    new CatalogListCache[IO] {
      def get(
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int
      ): IO[CachedPage] =
        if (failGet) IO.raiseError(boom) else IO.pure(CachedPage.Miss(0L))
      def set(
          generation: Long,
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int,
          catalogs: List[CatalogSummaryResponse],
          total: Long
      ): IO[Unit] = if (failSet) IO.raiseError(boom) else IO.unit
      def invalidate: IO[Unit] =
        if (failInvalidate) IO.raiseError(boom) else IO.unit
    }

  private def run(c: CatalogListCache[IO]) =
    for {
      store <- CatalogStore.inMemory[IO]
      _ <- store
        .create(details("Widget", "A widget", 1999), "sku-widget-1")
        .assumeCreated
      logger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes
        .routes[IO](store, logger, c, CatalogFixtures.operatorAuth)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
      )
      body <- response.as[List[CatalogSummaryResponse]]
      logged <- logger.logged
    } yield (response, body, logged.collect { case w: WARN => w })

  test("a cache read error falls back to the store and logs a WARN") {
    run(cache(failGet = true, failSet = false)).map {
      case (response, body, warns) =>
        assertEquals(response.status, Status.Ok)
        assertEquals(body.map(_.sku), List("sku-widget-1"))
        assertEquals(
          response.headers.get(ci"X-Total-Count").map(_.head.value),
          Some("1")
        )
        assert(
          clue(warns).exists(_.ctx.get("cache").contains("read_error"))
        )
    }
  }

  test("a cache write error still returns the page and logs a WARN") {
    run(cache(failGet = false, failSet = true)).map {
      case (response, body, warns) =>
        assertEquals(response.status, Status.Ok)
        assertEquals(body.map(_.sku), List("sku-widget-1"))
        assert(
          clue(warns).exists(_.ctx.get("cache").contains("write_error"))
        )
    }
  }

  test("an invalidate error still completes the write and logs a WARN") {
    for {
      store <- CatalogStore.inMemory[IO]
      logger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](
        store,
        logger,
        cache(failGet = false, failSet = false, failInvalidate = true),
        CatalogFixtures.operatorAuth
      )
      response <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
          .withEntity(
            CreateCatalogRequest("Widget", "A widget", 1999, "sku-widget-1")
          )
      )
      logged <- logger.logged
      (_, total) <- store.list(CatalogStatusFilter.All, 100, 0)
    } yield {
      assertEquals(response.status, Status.Created)
      assertEquals(total, 1L)
      assert(
        clue(logged.collect { case w: WARN => w })
          .exists(_.ctx.get("cache").contains("invalidate_error"))
      )
    }
  }
}
