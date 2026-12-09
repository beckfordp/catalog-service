// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.{CatalogStatus, CatalogStatusFilter}

import catalogservice.CatalogFixtures.{assumeCreated, details}
import cats.effect.IO
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.implicits._
import org.http4s.{Method, Request, Status}
import org.typelevel.log4cats.noop.NoOpLogger

class CatalogValidationRoutesSuite extends CatsEffectSuite {

  private def post(body: CreateCatalogRequest) =
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes
        .routes[IO](
          store,
          NoOpLogger[IO],
          CatalogFixtures.noOpListCache,
          CatalogFixtures.operatorAuth
        )
      response <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
          .withEntity(body)
      )
      error <- response.as[ErrorResponse]
      (_, total) <- store.list(CatalogStatusFilter.All, 100, 0)
    } yield (response.status, error, total)

  test("POST /catalogs with a negative price returns 400 and stores nothing") {
    post(CreateCatalogRequest("Widget", "A widget", -1, "sku-widget-1")).map {
      case (status, error, total) =>
        assertEquals(status, Status.BadRequest)
        assertEquals(
          error,
          ErrorResponse("priceCents must be at least 0, got -1")
        )
        assertEquals(total, 0L)
    }
  }

  test("POST /catalogs with a blank name returns 400") {
    post(CreateCatalogRequest(" ", "A widget", 1999, "sku-widget-1")).map {
      case (status, error, _) =>
        assertEquals(status, Status.BadRequest)
        assertEquals(error, ErrorResponse("name must not be blank"))
    }
  }

  test("POST /catalogs with a blank sku returns 400") {
    post(CreateCatalogRequest("Widget", "A widget", 1999, "")).map {
      case (status, error, _) =>
        assertEquals(status, Status.BadRequest)
        assertEquals(error, ErrorResponse("sku must not be blank"))
    }
  }

  List(Method.PATCH, Method.PUT).foreach { method =>
    test(
      s"$method /catalogs/{id} with a negative price returns 400, unchanged"
    ) {
      for {
        store <- CatalogStore.inMemory[IO]
        routes = CatalogRoutes
          .routes[IO](
            store,
            NoOpLogger[IO],
            CatalogFixtures.noOpListCache,
            CatalogFixtures.operatorAuth
          )
        created <- store
          .create(
            details("Widget", "A widget", 1999),
            "sku-widget-1"
          )
          .assumeCreated
        response <- routes.orNotFound.run(
          Request[IO](
            method,
            uri"/catalogs" / catalogservice.domain.CatalogId.render(created.id)
          )
            .putHeaders(CatalogFixtures.operatorHeader)
            .withEntity(UpdateCatalogRequest("Widget", "A widget", -5))
        )
        error <- response.as[ErrorResponse]
        after <- store.get(created.id)
      } yield {
        assertEquals(response.status, Status.BadRequest)
        assertEquals(
          error,
          ErrorResponse("priceCents must be at least 0, got -5")
        )
        assertEquals(after.map(_.priceCents), Some(1999))
      }
    }
  }

  test(
    "POST /catalogs with a non-https image url returns 400, stores nothing"
  ) {
    post(
      CreateCatalogRequest(
        "Widget",
        "A widget",
        1999,
        "sku-widget-1",
        imageUrl = Some("http://example.com/a.jpg"),
        imageAlt = Some("A widget")
      )
    ).map { case (status, error, total) =>
      assertEquals(status, Status.BadRequest)
      assertEquals(
        error,
        ErrorResponse("imageUrl must be an absolute https URL")
      )
      assertEquals(total, 0L)
    }
  }

  test("PATCH /catalogs/{id} with alt text but no url returns 400, unchanged") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes
        .routes[IO](
          store,
          NoOpLogger[IO],
          CatalogFixtures.noOpListCache,
          CatalogFixtures.operatorAuth
        )
      created <- store
        .create(details("Widget", "A widget", 1999), "sku-1")
        .assumeCreated
      response <- routes.orNotFound.run(
        Request[IO](
          Method.PATCH,
          uri"/catalogs" / catalogservice.domain.CatalogId.render(created.id)
        )
          .putHeaders(CatalogFixtures.operatorHeader)
          .withEntity(
            UpdateCatalogRequest(
              "Changed",
              "A widget",
              1999,
              imageAlt = Some("A widget")
            )
          )
      )
      error <- response.as[ErrorResponse]
      after <- store.get(created.id)
    } yield {
      assertEquals(response.status, Status.BadRequest)
      assertEquals(error, ErrorResponse("imageAlt requires imageUrl"))
      assertEquals(after.map(_.name), Some("Widget"))
    }
  }

  test("POST /catalogs with an existing SKU returns 409 and stores nothing") {
    for {
      store <- CatalogStore.inMemory[IO]
      routes = CatalogRoutes
        .routes[IO](
          store,
          NoOpLogger[IO],
          CatalogFixtures.noOpListCache,
          CatalogFixtures.operatorAuth
        )
      _ <- store.create(details("Widget", "", 1999), "sku-dup-1").assumeCreated
      response <- routes.orNotFound.run(
        Request[IO](Method.POST, uri"/catalogs")
          .putHeaders(CatalogFixtures.operatorHeader)
          .withEntity(
            CreateCatalogRequest("Gadget", "", 2999, "sku-dup-1")
          )
      )
      error <- response.as[ErrorResponse]
      (_, total) <- store.list(CatalogStatusFilter.All, 100, 0)
    } yield {
      assertEquals(response.status, Status.Conflict)
      assertEquals(
        error,
        ErrorResponse("sku already exists: sku-dup-1")
      )
      assertEquals(total, 1L)
    }
  }
}
