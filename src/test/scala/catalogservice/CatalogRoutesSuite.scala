// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.CatalogFixtures.details
import cats.effect.IO
import cats.syntax.all._
import catalogservice.domain.{
  Catalog,
  CatalogDetails,
  CatalogId,
  SkuAlreadyExists
}
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.implicits._
import org.http4s.{Method, Request, Status}
import org.typelevel.log4cats.noop.NoOpLogger
import org.typelevel.log4cats.testing.StructuredTestingLogger
import org.typelevel.log4cats.testing.StructuredTestingLogger.{
  ERROR,
  INFO,
  WARN
}
import org.typelevel.ci.CIStringSyntax
import purerest.tracing.{ServerTracing, Tracing}

import scala.concurrent.duration._

class CatalogRoutesSuite extends CatsEffectSuite {

  private val unknownCatalogId = java.util.UUID.randomUUID().toString

  /** Used by every test that isn't specifically exercising cache-aside behavior -
    * always a miss, never actually caches anything.
    */
  private val noOpListCache: CatalogListCache[IO] =
    new CatalogListCache[IO] {
      def get(
          limit: Int,
          offset: Int
      ): IO[Option[(List[CatalogSummaryResponse], Long)]] = IO.pure(None)
      def set(
          limit: Int,
          offset: Int,
          catalogs: List[CatalogSummaryResponse],
          total: Long
      ): IO[Unit] = IO.unit
    }

  private def failingStore(error: Throwable): CatalogStore[IO] =
    new CatalogStore[IO] {
      def create(
          d: CatalogDetails,
          sku: String
      ): IO[Either[SkuAlreadyExists, Catalog]] =
        IO.raiseError(error)
      def get(id: CatalogId): IO[Option[Catalog]] = IO.pure(None)
      def update(id: CatalogId, d: CatalogDetails): IO[Option[Catalog]] =
        IO.raiseError(error)
      def delete(id: CatalogId): IO[Boolean] = IO.raiseError(error)
      def list(limit: Int, offset: Int): IO[(List[Catalog], Long)] =
        IO.raiseError(error)
      def ping: IO[Boolean] = IO.raiseError(error)
    }

  test("POST /catalogs returns 201 with the created entity") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      request = Request[IO](Method.POST, uri"/catalogs")
        .withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      response <- routes.orNotFound.run(request)
      entity <- response.as[CatalogResponse]
    } yield {
      assertEquals(response.status, Status.Created)
      assert(entity.id.toString.nonEmpty)
    }
  }

  test("GET /catalogs/{id} returns 200 with the persisted entity") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      getResponse <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / created.id)
      )
      fetched <- getResponse.as[CatalogResponse]
    } yield {
      assertEquals(getResponse.status, Status.Ok)
      assertEquals(fetched, created)
    }
  }

  test(
    "GET /catalogs/{id} returns 404 with a JSON error body for an unknown id"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / unknownCatalogId)
      )
      body <- response.as[io.circe.Json]
    } yield {
      assertEquals(response.status, Status.NotFound)
      assert(
        body.asObject.exists(_.contains("error")),
        s"expected a JSON error body, got: $body"
      )
    }
  }

  test(
    "POST /catalogs logs a received-request line and a completed line with structured context"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      request = Request[IO](Method.POST, uri"/catalogs")
        .withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      response <- routes.orNotFound.run(request)
      entity <- response.as[CatalogResponse]
      logged <- testLogger.logged
    } yield {
      val infos = logged.collect { case m: INFO => m }
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("received") &&
            m.ctx.get("method").contains("POST")
        ),
        s"expected a received-request INFO line with method context, got: $infos"
      )
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("completed") &&
            m.ctx.get("catalog_id").contains(entity.id)
        ),
        s"expected a completed INFO line with catalog_id context, got: $infos"
      )
    }
  }

  test(
    "POST /catalogs logs an ERROR with the raised throwable when persisting the entity fails"
  ) {
    val boom = new RuntimeException("boom")
    for {
      testLogger <- IO.pure(StructuredTestingLogger.impl[IO]())
      routes = CatalogRoutes
        .routes[IO](failingStore(boom), testLogger, noOpListCache)
      request = Request[IO](Method.POST, uri"/catalogs")
        .withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      response <- routes.orNotFound.run(request)
      logged <- testLogger.logged
    } yield {
      assertEquals(response.status, Status.InternalServerError)
      val errors = logged.collect { case m: ERROR => m }
      assert(
        errors.exists(m => m.throwOpt.contains(boom)),
        s"expected an ERROR line with the raised throwable, got: $errors"
      )
    }
  }

  test("GET /catalogs/{id} returns 400 for a malformed (non-UUID) id") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / "not-a-uuid")
      )
    } yield assertEquals(response.status, Status.BadRequest)
  }

  test(
    "GET /catalogs/{id} logs a received-request line and a completed line for a found entity"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      _ <- testLogger.logged // drain POST's own log lines before the GET
      getResponse <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / created.id)
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(getResponse.status, Status.Ok)
      val infos = logged.collect { case m: INFO => m }
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("received") &&
            m.ctx.get("method").contains("GET") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a received-request INFO line with method/id context, got: $infos"
      )
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("completed") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a completed INFO line with id context, got: $infos"
      )
    }
  }

  test(
    "GET /catalogs/{id} logs a WARN for an unknown id"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / unknownCatalogId)
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(response.status, Status.NotFound)
      val warns = logged.collect { case m: WARN => m }
      assert(
        warns.exists(m =>
          m.message.toLowerCase.contains("not found") &&
            m.ctx.get("catalog_id").contains(unknownCatalogId)
        ),
        s"expected a 'not found' WARN line with id context, got: $warns"
      )
    }
  }

  test("PATCH /catalogs/{id} returns 200 with the updated entity") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      patchResponse <- routes.orNotFound.run(
        Request[IO](Method.PATCH, uri"/catalogs" / created.id)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      updated <- patchResponse.as[CatalogResponse]
    } yield {
      assertEquals(patchResponse.status, Status.Ok)
      assertEquals(updated.id, created.id)
    }
  }

  test(
    "PATCH /catalogs/{id} returns 404 with a JSON error body for an unknown id"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.PATCH, uri"/catalogs" / unknownCatalogId)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      body <- response.as[io.circe.Json]
    } yield {
      assertEquals(response.status, Status.NotFound)
      assert(
        body.asObject.exists(_.contains("error")),
        s"expected a JSON error body, got: $body"
      )
    }
  }

  test(
    "PATCH /catalogs/{id} logs a received-request line and a completed line for a found entity"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      _ <- testLogger.logged // drain POST's own log lines before the PATCH
      patchResponse <- routes.orNotFound.run(
        Request[IO](Method.PATCH, uri"/catalogs" / created.id)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(patchResponse.status, Status.Ok)
      val infos = logged.collect { case m: INFO => m }
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("received") &&
            m.ctx.get("method").contains("PATCH") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a received-request INFO line with method/id context, got: $infos"
      )
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("completed") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a completed INFO line with id context, got: $infos"
      )
    }
  }

  test("PATCH /catalogs/{id} logs a WARN for an unknown id") {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.PATCH, uri"/catalogs" / unknownCatalogId)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(response.status, Status.NotFound)
      val warns = logged.collect { case m: WARN => m }
      assert(
        warns.exists(m =>
          m.message.toLowerCase.contains("not found") &&
            m.ctx.get("catalog_id").contains(unknownCatalogId)
        ),
        s"expected a 'not found' WARN line with id context, got: $warns"
      )
    }
  }

  test(
    "DELETE /catalogs/{id} returns 204, and a subsequent GET returns 404"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      deleteResponse <- routes.orNotFound.run(
        Request[IO](Method.DELETE, uri"/catalogs" / created.id)
      )
      getResponse <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs" / created.id)
      )
    } yield {
      assertEquals(deleteResponse.status, Status.NoContent)
      assertEquals(getResponse.status, Status.NotFound)
    }
  }

  test(
    "DELETE /catalogs/{id} returns 404 with a JSON error body for an unknown id"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.DELETE, uri"/catalogs" / unknownCatalogId)
      )
      body <- response.as[io.circe.Json]
    } yield {
      assertEquals(response.status, Status.NotFound)
      assert(
        body.asObject.exists(_.contains("error")),
        s"expected a JSON error body, got: $body"
      )
    }
  }

  test(
    "DELETE /catalogs/{id} logs a received-request line and a completed line for a found entity"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      _ <- testLogger.logged // drain POST's own log lines before the DELETE
      deleteResponse <- routes.orNotFound.run(
        Request[IO](Method.DELETE, uri"/catalogs" / created.id)
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(deleteResponse.status, Status.NoContent)
      val infos = logged.collect { case m: INFO => m }
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("received") &&
            m.ctx.get("method").contains("DELETE") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a received-request INFO line with method/id context, got: $infos"
      )
      assert(
        infos.exists(m =>
          m.message.toLowerCase.contains("completed") &&
            m.ctx.get("catalog_id").contains(created.id)
        ),
        s"expected a completed INFO line with id context, got: $infos"
      )
    }
  }

  test("DELETE /catalogs/{id} logs a WARN for an unknown id") {
    for {
      store <- CatalogStore.inMemory[IO]
      testLogger = StructuredTestingLogger.impl[IO]()
      routes = CatalogRoutes.routes[IO](store, testLogger, noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.DELETE, uri"/catalogs" / unknownCatalogId)
      )
      logged <- testLogger.logged
    } yield {
      assertEquals(response.status, Status.NotFound)
      val warns = logged.collect { case m: WARN => m }
      assert(
        warns.exists(m =>
          m.message.toLowerCase.contains("not found") &&
            m.ctx.get("catalog_id").contains(unknownCatalogId)
        ),
        s"expected a 'not found' WARN line with id context, got: $warns"
      )
    }
  }

  test("PUT /catalogs/{id} returns 200 with the replaced entity") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      created <- postResponse.as[CatalogResponse]
      putResponse <- routes.orNotFound.run(
        Request[IO](Method.PUT, uri"/catalogs" / created.id)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      replaced <- putResponse.as[CatalogResponse]
    } yield {
      assertEquals(putResponse.status, Status.Ok)
      assertEquals(replaced.id, created.id)
    }
  }

  test(
    "PUT /catalogs/{id} returns 404 with a JSON error body for an unknown id"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.PUT, uri"/catalogs" / unknownCatalogId)
          .withEntity(
            UpdateCatalogRequest("Widget", "A very fine widget", 1999)
          )
      )
      body <- response.as[io.circe.Json]
    } yield {
      assertEquals(response.status, Status.NotFound)
      assert(
        body.asObject.exists(_.contains("error")),
        s"expected a JSON error body, got: $body"
      )
    }
  }

  test(
    "GET /catalogs with no query params returns up to 20 catalogs newest-first with X-Total-Count"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      first <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      firstEntity <- first.as[CatalogResponse]
      _ <- IO.sleep(2.millis)
      second <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Gadget",
            "A very fine gadget",
            2999,
            "sku-gadget-1"
          )
        )
      )
      secondEntity <- second.as[CatalogResponse]
      response <- routes.orNotFound.run(Request[IO](Method.GET, uri"/catalogs"))
      body <- response.as[List[CatalogSummaryResponse]]
    } yield {
      assertEquals(response.status, Status.Ok)
      assertEquals(body.map(_.id), List(secondEntity.id, firstEntity.id))
      assertEquals(
        response.headers.get(ci"X-Total-Count").map(_.head.value),
        Some("2")
      )
    }
  }

  test("GET /catalogs respects limit and offset") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      _ <- List(
        ("Widget", "A very fine widget", 1999, "sku-widget-1"),
        ("Gadget", "A very fine gadget", 2999, "sku-gadget-1"),
        ("Gizmo", "A very fine gizmo", 3999, "sku-gizmo-1"),
        ("Doohickey", "A very fine doohickey", 4999, "sku-doohickey-1"),
        ("Thingamajig", "A very fine thingamajig", 5999, "sku-thingamajig-1")
      ).traverse { case (name, description, priceCents, sku) =>
        routes.orNotFound.run(
          Request[IO](Method.POST, uri"/catalogs")
            .withEntity(
              CreateCatalogRequest(name, description, priceCents, sku)
            )
        ) <* IO.sleep(2.millis)
      }
      response <- routes.orNotFound.run(
        Request[IO](
          Method.GET,
          uri"/catalogs".withQueryParam("limit", 2).withQueryParam("offset", 1)
        )
      )
      body <- response.as[List[CatalogSummaryResponse]]
    } yield {
      assertEquals(response.status, Status.Ok)
      assertEquals(body.map(_.name), List("Doohickey", "Gizmo"))
      assertEquals(
        response.headers.get(ci"X-Total-Count").map(_.head.value),
        Some("5")
      )
    }
  }

  test(
    "GET /catalogs on an empty store returns 200 with [] and X-Total-Count: 0"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(Request[IO](Method.GET, uri"/catalogs"))
      body <- response.as[List[CatalogSummaryResponse]]
    } yield {
      assertEquals(response.status, Status.Ok)
      assertEquals(body, Nil)
      assertEquals(
        response.headers.get(ci"X-Total-Count").map(_.head.value),
        Some("0")
      )
    }
  }

  test("GET /catalogs with limit<=0 returns 400") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs".withQueryParam("limit", 0))
      )
    } yield assertEquals(response.status, Status.BadRequest)
  }

  test("GET /catalogs with limit>100 returns 400") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs".withQueryParam("limit", 101))
      )
    } yield assertEquals(response.status, Status.BadRequest)
  }

  test("GET /catalogs with offset<0 returns 400") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/catalogs".withQueryParam("offset", -1))
      )
    } yield assertEquals(response.status, Status.BadRequest)
  }

  test(
    "wrapped routes (with tracing middleware) record a span for a handled request"
  ) {
    Tracing.test[IO]("catalog-service-test").use { testTracer =>
      for {
        store <- CatalogStore.inMemory[IO]
        routes = ServerTracing.middleware(testTracer.tracer)(
          CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
        )
        request = Request[IO](Method.POST, uri"/catalogs")
          .withEntity(
            CreateCatalogRequest(
              "Widget",
              "A very fine widget",
              1999,
              "sku-widget-1"
            )
          )
        response <- routes.orNotFound.run(request)
        spans <- testTracer.finishedSpans
      } yield {
        assertEquals(response.status, Status.Created)
        assertEquals(spans.map(_.getName), List("POST /catalogs"))
      }
    }
  }

  test(
    "GET /catalogs serves from cache on a second call without querying the store again"
  ) {
    for {
      baseStore <- CatalogStore.inMemory[IO]
      callCount <- IO.ref(0)
      countingStore = new CatalogStore[IO] {
        def create(
            d: CatalogDetails,
            sku: String
        ): IO[Either[SkuAlreadyExists, Catalog]] =
          baseStore.create(d, sku)
        def get(id: CatalogId): IO[Option[Catalog]] = baseStore.get(id)
        def update(id: CatalogId, d: CatalogDetails): IO[Option[Catalog]] =
          baseStore.update(id, d)
        def delete(id: CatalogId): IO[Boolean] = baseStore.delete(id)
        def list(limit: Int, offset: Int): IO[(List[Catalog], Long)] =
          callCount.update(_ + 1) *> baseStore.list(limit, offset)
        def ping: IO[Boolean] = baseStore.ping
      }
      cache <- CatalogListCache.inMemory[IO]
      routes = CatalogRoutes.routes[IO](countingStore, NoOpLogger[IO], cache)
      _ <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      first <- routes.orNotFound.run(Request[IO](Method.GET, uri"/catalogs"))
      firstBody <- first.as[List[CatalogSummaryResponse]]
      second <- routes.orNotFound.run(Request[IO](Method.GET, uri"/catalogs"))
      secondBody <- second.as[List[CatalogSummaryResponse]]
      calls <- callCount.get
    } yield {
      assertEquals(first.status, Status.Ok)
      assertEquals(second.status, Status.Ok)
      assertEquals(firstBody, secondBody)
      assertEquals(
        first.headers.get(ci"X-Total-Count").map(_.head.value),
        second.headers.get(ci"X-Total-Count").map(_.head.value)
      )
      assertEquals(calls, 1)
    }
  }

  test("GET /catalogs with different limit/offset is a separate cache entry") {
    for {
      baseStore <- CatalogStore.inMemory[IO]
      callCount <- IO.ref(0)
      countingStore = new CatalogStore[IO] {
        def create(
            d: CatalogDetails,
            sku: String
        ): IO[Either[SkuAlreadyExists, Catalog]] =
          baseStore.create(d, sku)
        def get(id: CatalogId): IO[Option[Catalog]] = baseStore.get(id)
        def update(id: CatalogId, d: CatalogDetails): IO[Option[Catalog]] =
          baseStore.update(id, d)
        def delete(id: CatalogId): IO[Boolean] = baseStore.delete(id)
        def list(limit: Int, offset: Int): IO[(List[Catalog], Long)] =
          callCount.update(_ + 1) *> baseStore.list(limit, offset)
        def ping: IO[Boolean] = baseStore.ping
      }
      cache <- CatalogListCache.inMemory[IO]
      routes = CatalogRoutes.routes[IO](countingStore, NoOpLogger[IO], cache)
      _ <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(
          CreateCatalogRequest(
            "Widget",
            "A very fine widget",
            1999,
            "sku-widget-1"
          )
        )
      )
      _ <- routes.orNotFound.run(
        Request[IO](
          Method.GET,
          uri"/catalogs".withQueryParam("limit", 20).withQueryParam("offset", 0)
        )
      )
      _ <- routes.orNotFound.run(
        Request[IO](
          Method.GET,
          uri"/catalogs".withQueryParam("limit", 5).withQueryParam("offset", 0)
        )
      )
      calls <- callCount.get
    } yield assertEquals(calls, 2)
  }

  private val imageUrl = "https://images.unsplash.com/photo-1?w=800"

  private val fullCreate = CreateCatalogRequest(
    "Widget",
    "A very fine widget",
    1999,
    "sku-widget-1",
    longDescription = Some("A long paragraph about the widget."),
    imageUrl = Some(imageUrl),
    imageAlt = Some("A widget")
  )

  test("POST then GET /catalogs/{id} round-trip long description and image") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      postResponse <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(fullCreate)
      )
      created <- postResponse.as[CatalogResponse]
      fetched <- routes.orNotFound
        .run(Request[IO](Method.GET, uri"/catalogs" / created.id))
        .flatMap(_.as[CatalogResponse])
    } yield {
      assertEquals(postResponse.status, Status.Created)
      assertEquals(
        (created.longDescription, created.imageUrl, created.imageAlt),
        (fullCreate.longDescription, fullCreate.imageUrl, fullCreate.imageAlt)
      )
      assertEquals(fetched, created)
    }
  }

  List(Method.PATCH, Method.PUT).foreach { method =>
    test(s"$method /catalogs/{id} sets new copy and image") {
      for {
        store <- CatalogStore.inMemory[IO]
        routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
        created <- routes.orNotFound
          .run(
            Request[IO](Method.POST, uri"/catalogs").withEntity(
              CreateCatalogRequest("Widget", "Plain", 1999, "sku-widget-1")
            )
          )
          .flatMap(_.as[CatalogResponse])
        response <- routes.orNotFound.run(
          Request[IO](method, uri"/catalogs" / created.id).withEntity(
            UpdateCatalogRequest(
              "Widget",
              "Plain",
              1999,
              longDescription = Some("Now with a story."),
              imageUrl = Some(imageUrl),
              imageAlt = Some("A widget")
            )
          )
        )
        updated <- response.as[CatalogResponse]
      } yield {
        assertEquals(response.status, Status.Ok)
        assertEquals(
          (updated.longDescription, updated.imageUrl, updated.imageAlt),
          (Some("Now with a story."), Some(imageUrl), Some("A widget"))
        )
      }
    }
  }

  test("PATCH /catalogs/{id} omitting copy and image clears them") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      created <- routes.orNotFound
        .run(Request[IO](Method.POST, uri"/catalogs").withEntity(fullCreate))
        .flatMap(_.as[CatalogResponse])
      updated <- routes.orNotFound
        .run(
          Request[IO](Method.PATCH, uri"/catalogs" / created.id).withEntity(
            io.circe.Json.obj(
              "name" -> io.circe.Json.fromString("Widget"),
              "description" -> io.circe.Json.fromString("Plain"),
              "priceCents" -> io.circe.Json.fromInt(1999)
            )
          )
        )
        .flatMap(_.as[CatalogResponse])
    } yield assertEquals(
      (updated.longDescription, updated.imageUrl, updated.imageAlt),
      (None, None, None)
    )
  }

  test("GET /catalogs items carry the image but not the long description") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes.routes[IO](store, NoOpLogger[IO], noOpListCache)
      _ <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs").withEntity(fullCreate)
      )
      body <- routes.orNotFound
        .run(Request[IO](Method.GET, uri"/catalogs"))
        .flatMap(_.as[io.circe.Json])
    } yield {
      val item = body.asArray.flatMap(_.headOption).flatMap(_.asObject)
      assertEquals(
        item.flatMap(_("imageUrl")).flatMap(_.asString),
        Some(imageUrl)
      )
      assertEquals(
        item.flatMap(_("imageAlt")).flatMap(_.asString),
        Some("A widget")
      )
      assert(
        item.exists(!_.contains("longDescription")),
        s"list item must not carry longDescription, got: $item"
      )
    }
  }
}
