// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.IO
import cats.syntax.all._
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.implicits._
import org.http4s.{HttpApp, Method, Request, Response, Status, Uri}
import org.typelevel.ci._
import org.typelevel.log4cats.noop.NoOpLogger
import purerest.docs.Docs

/** gluon ADM-15: retire/restore via PATCH/PUT `status`, list `status` filter.
  */
class CatalogStatusRoutesSuite extends CatsEffectSuite {

  /** Routes over an in-memory store and a real (in-memory) list cache, so
    * filtered pages are cached and must be invalidated by status changes.
    */
  private val app: IO[HttpApp[IO]] =
    for {
      store <- CatalogStore.inMemory[IO]
      cache <- CatalogListCache.inMemory[IO]
    } yield CatalogRoutes
      .routes[IO](store, NoOpLogger[IO], cache, CatalogFixtures.operatorAuth)
      .orNotFound

  private def create(app: HttpApp[IO], sku: String): IO[CatalogResponse] =
    app
      .run(
        Request[IO](Method.POST, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
          .withEntity(CreateCatalogRequest(sku, "", 100, sku))
      )
      .flatMap(_.as[CatalogResponse])

  private def update(
      app: HttpApp[IO],
      method: Method,
      c: CatalogResponse,
      status: Option[String],
      name: String = "renamed"
  ): IO[Response[IO]] =
    app.run(
      Request[IO](method, Uri.unsafeFromString(s"/catalogs/${c.id}"))
        .putHeaders(CatalogFixtures.operatorHeader)
        .withEntity(
          UpdateCatalogRequest(name, "", 100, status = status)
        )
    )

  private def list(
      app: HttpApp[IO],
      query: String
  ): IO[(Status, List[String], Option[String])] =
    app
      .run(
        Request[IO](Method.GET, Uri.unsafeFromString(s"/catalogs$query"))
          .putHeaders(CatalogFixtures.operatorHeader)
      )
      .flatMap { r =>
        val total = r.headers.get(ci"X-Total-Count").map(_.head.value)
        if (r.status == Status.Ok)
          r.as[List[CatalogSummaryResponse]]
            .map(l => (r.status, l.map(_.sku), total))
        else IO.pure((r.status, Nil, total))
      }

  test("POST /catalogs creates an active entry") {
    for {
      a <- app
      c <- create(a, "sku-a")
    } yield assertEquals(c.status, "active")
  }

  List(Method.PATCH, Method.PUT).foreach { method =>
    test(s"$method with status retired retires; GET by id still returns it") {
      for {
        a <- app
        c <- create(a, "sku-a")
        r <- update(a, method, c, Some("retired"))
        body <- r.as[CatalogResponse]
        got <- a.run(
          Request[IO](Method.GET, Uri.unsafeFromString(s"/catalogs/${c.id}"))
            .putHeaders(CatalogFixtures.operatorHeader)
        )
        gotBody <- got.as[CatalogResponse]
      } yield {
        assertEquals(r.status, Status.Ok)
        assertEquals(body.status, "retired")
        assertEquals(got.status, Status.Ok)
        assertEquals(gotBody.status, "retired")
      }
    }

    test(s"$method without status leaves a retired entry retired") {
      for {
        a <- app
        c <- create(a, "sku-a")
        _ <- update(a, method, c, Some("retired"))
        r <- update(a, method, c, None, name = "edited")
        body <- r.as[CatalogResponse]
      } yield assertEquals((body.name, body.status), ("edited", "retired"))
    }

    test(s"$method with an unknown status returns 400 and changes nothing") {
      for {
        a <- app
        c <- create(a, "sku-a")
        r <- update(a, method, c, Some("deleted"))
        error <- r.as[ErrorResponse]
        got <- a.run(
          Request[IO](Method.GET, Uri.unsafeFromString(s"/catalogs/${c.id}"))
            .putHeaders(CatalogFixtures.operatorHeader)
        )
        gotBody <- got.as[CatalogResponse]
      } yield {
        assertEquals(r.status, Status.BadRequest)
        assertEquals(
          error,
          ErrorResponse("status must be one of active, retired")
        )
        assertEquals((gotBody.name, gotBody.status), ("sku-a", "active"))
      }
    }
  }

  test(
    "GET /catalogs filters by status (default active) with matching totals"
  ) {
    for {
      a <- app
      _ <- create(a, "sku-a")
      b <- create(a, "sku-b")
      _ <- create(a, "sku-c")
      _ <- update(a, Method.PATCH, b, Some("retired"), name = "sku-b")
      default <- list(a, "")
      active <- list(a, "?status=active")
      retired <- list(a, "?status=retired")
      all <- list(a, "?status=all")
    } yield {
      assertEquals(default, (Status.Ok, List("sku-c", "sku-a"), Some("2")))
      assertEquals(active, default)
      assertEquals(retired, (Status.Ok, List("sku-b"), Some("1")))
      assertEquals(all, (Status.Ok, List("sku-c", "sku-b", "sku-a"), Some("3")))
    }
  }

  test("GET /catalogs with an unknown status returns 400") {
    for {
      a <- app
      r <- a.run(
        Request[IO](Method.GET, uri"/catalogs?status=deleted")
          .putHeaders(CatalogFixtures.operatorHeader)
      )
      error <- r.as[ErrorResponse]
    } yield {
      assertEquals(r.status, Status.BadRequest)
      assertEquals(
        error,
        ErrorResponse("status must be one of active, retired, all")
      )
    }
  }

  test("retire and restore show up in warm cached pages immediately") {
    for {
      a <- app
      c <- create(a, "sku-a")
      warmActive <- list(a, "")
      warmRetired <- list(a, "?status=retired")
      _ <- update(a, Method.PATCH, c, Some("retired"), name = "sku-a")
      afterRetire <- (list(a, ""), list(a, "?status=retired")).tupled
      _ <- update(a, Method.PATCH, c, Some("active"), name = "sku-a")
      afterRestore <- list(a, "")
    } yield {
      assertEquals(warmActive._2, List("sku-a"))
      assertEquals(warmRetired._2, Nil)
      assertEquals(afterRetire._1._2 -> afterRetire._2._2, Nil -> List("sku-a"))
      assertEquals(afterRestore._2, List("sku-a"))
    }
  }

  test("list items carry status") {
    for {
      a <- app
      _ <- create(a, "sku-a")
      r <- a.run(
        Request[IO](Method.GET, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
      )
      items <- r.as[List[CatalogSummaryResponse]]
    } yield assertEquals(items.map(_.status), List("active"))
  }

  test("docs describe the status field, query param and DELETE guidance") {
    for {
      store <- CatalogStore.inMemory[IO]
      cache <- CatalogListCache.inMemory[IO]
      logger = NoOpLogger[IO]
      routes = Docs.routes[IO](
        "Catalog Service",
        "1.0",
        List(
          CatalogRoutes.updateCatalogServerEndpoint[IO](
            store,
            logger,
            cache,
            CatalogFixtures.operatorAuth
          ),
          CatalogRoutes.deleteCatalogServerEndpoint[IO](
            store,
            logger,
            cache,
            CatalogFixtures.operatorAuth
          ),
          CatalogRoutes.listCatalogsServerEndpoint[IO](store, logger, cache)
        )
      )
      docs <- routes.orNotFound
        .run(
          Request[IO](Method.GET, uri"/docs/docs.yaml")
            .putHeaders(CatalogFixtures.operatorHeader)
        )
        .flatMap(_.bodyText.compile.string)
        // YAML folds long descriptions across lines.
        .map(_.replaceAll("\\s+", " "))
    } yield {
      assert(clue(docs).contains("`active` (default), `retired` or `all`."))
      assert(docs.contains("Omitted leaves the status unchanged"))
      assert(
        docs.contains("`status` not active, retired or all, or `q` over 100")
      )
      assert(
        docs.contains("Hard delete, for dev cleanup; operators retire instead")
      )
      assert(docs.contains("Total entries matching `status`"))
    }
  }
}
