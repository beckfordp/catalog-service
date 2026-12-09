// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.CatalogStatusFilter
import cats.effect.{IO, Ref}
import cats.syntax.all._
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.implicits._
import org.http4s.{HttpApp, Method, Request, Status, Uri}
import org.typelevel.ci._
import org.typelevel.log4cats.noop.NoOpLogger
import purerest.docs.Docs

/** gluon ADM-18: `GET /catalogs?q=` admin search. */
class CatalogSearchRoutesSuite extends CatsEffectSuite {

  /** Counts cache reads and writes, delegating to an in-memory cache. */
  private def countingCache(
      calls: Ref[IO, List[String]]
  ): IO[CatalogListCache[IO]] =
    CatalogListCache.inMemory[IO].map { base =>
      new CatalogListCache[IO] {
        def get(f: CatalogStatusFilter, limit: Int, offset: Int) =
          calls.update(_ :+ "get") *> base.get(f, limit, offset)
        def set(
            g: Long,
            f: CatalogStatusFilter,
            limit: Int,
            offset: Int,
            c: List[CatalogSummaryResponse],
            t: Long
        ) = calls.update(_ :+ "set") *> base.set(g, f, limit, offset, c, t)
        def invalidate = base.invalidate
      }
    }

  private def setup: IO[(HttpApp[IO], Ref[IO, List[String]])] =
    for {
      calls <- Ref.of[IO, List[String]](Nil)
      store <- CatalogStore.inMemory[IO]
      cache <- countingCache(calls)
      app = CatalogRoutes
        .routes[IO](store, NoOpLogger[IO], cache, CatalogFixtures.operatorAuth)
        .orNotFound
      _ <- List(
        "Rolex Submariner" -> "watch-rolex-submariner",
        "Omega Seamaster" -> "watch-omega-seamaster",
        "Tudor Black Bay" -> "watch-tudor-bb"
      ).traverse_ { case (name, sku) =>
        app.run(
          Request[IO](Method.POST, uri"/catalogs")
            .putHeaders(CatalogFixtures.operatorHeader)
            .withEntity(CreateCatalogRequest(name, "", 100, sku))
        )
      }
      _ <- calls.set(Nil)
    } yield (app, calls)

  private def get(app: HttpApp[IO], query: String) =
    app.run(Request[IO](Method.GET, Uri.unsafeFromString(s"/catalogs$query")))

  private def listed(
      app: HttpApp[IO],
      query: String
  ): IO[(List[String], Option[String])] =
    get(app, query).flatMap(r =>
      r.as[List[CatalogSummaryResponse]]
        .map(l =>
          (l.map(_.sku), r.headers.get(ci"X-Total-Count").map(_.head.value))
        )
    )

  test("q matches name or SKU case-insensitively, with the match total") {
    for {
      (app, _) <- setup
      byName <- listed(app, "?q=SEAMASTER")
      bySku <- listed(app, "?q=tudor-bb")
      broad <- listed(app, "?q=watch&limit=1")
    } yield {
      assertEquals(byName, (List("watch-omega-seamaster"), Some("1")))
      assertEquals(bySku, (List("watch-tudor-bb"), Some("1")))
      assertEquals(broad, (List("watch-tudor-bb"), Some("3")))
    }
  }

  test("blank q is no search") {
    for {
      (app, _) <- setup
      blank <- listed(app, "?q=%20%20")
      none <- listed(app, "")
    } yield assertEquals(blank, none)
  }

  test("searches bypass the list cache; unsearched pages still use it") {
    for {
      (app, calls) <- setup
      _ <- listed(app, "?q=rolex")
      _ <- listed(app, "?q=rolex")
      searched <- calls.getAndSet(Nil)
      _ <- listed(app, "")
      unsearched <- calls.get
    } yield {
      assertEquals(searched, Nil)
      assertEquals(unsearched, List("get", "set"))
    }
  }

  test("q over 100 characters is 400, after pagination and status") {
    val long = "a" * 101
    for {
      (app, _) <- setup
      tooLong <- get(app, s"?q=$long")
      body <- tooLong.as[ErrorResponse]
      withBadLimit <- get(app, s"?q=$long&limit=0").flatMap(_.as[ErrorResponse])
      withBadStatus <- get(app, s"?q=$long&status=x").flatMap(
        _.as[ErrorResponse]
      )
      exactly100 <- get(app, s"?q=${"a" * 100}")
    } yield {
      assertEquals(tooLong.status, Status.BadRequest)
      assertEquals(body, ErrorResponse("q must be at most 100 characters"))
      assertEquals(withBadLimit, ErrorResponse("Invalid pagination parameters"))
      assertEquals(
        withBadStatus,
        ErrorResponse("status must be one of active, retired, all")
      )
      assertEquals(exactly100.status, Status.Ok)
    }
  }

  test("docs describe q, the total and the 400") {
    for {
      store <- CatalogStore.inMemory[IO]
      cache <- CatalogListCache.inMemory[IO]
      routes = Docs.routes[IO](
        "Catalog Service",
        "1.0",
        List(
          CatalogRoutes
            .listCatalogsServerEndpoint[IO](store, NoOpLogger[IO], cache)
        )
      )
      docs <- routes.orNotFound
        .run(Request[IO](Method.GET, uri"/docs/docs.yaml"))
        .flatMap(_.bodyText.compile.string)
        .map(_.replaceAll("\\s+", " "))
    } yield {
      assert(
        clue(docs).contains(
          "Case-insensitive substring of `name` or `sku`; trimmed, blank = no search, at most 100 characters. Searches are not cached."
        )
      )
      assert(docs.contains("submariner"))
      assert(
        docs.contains(
          "Total entries matching `status` and `q`, independent of limit/offset."
        )
      )
      assert(
        docs.contains(
          "`limit` outside 1–100, `offset` < 0, `status` not active, retired or all, or `q` over 100 characters."
        )
      )
      assert(
        docs.contains(
          "Optional `q` searches name and SKU (admin search). Unsearched pages are cached per (status, limit, offset) with a 60s default TTL; every write invalidates all cached pages; falls back to Postgres if Redis fails. Bad limit/offset/status/q → 400."
        )
      )
    }
  }
}
