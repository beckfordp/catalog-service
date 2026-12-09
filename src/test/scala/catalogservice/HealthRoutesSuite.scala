// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.{CatalogSearch, CatalogStatus, CatalogStatusFilter}

import cats.effect.IO
import catalogservice.domain.{
  Catalog,
  CatalogDetails,
  CatalogId,
  SkuAlreadyExists
}
import munit.CatsEffectSuite
import org.http4s.implicits._
import org.http4s.{Method, Request, Status}

class HealthRoutesSuite extends CatsEffectSuite {

  private val readyStore: CatalogStore[IO] =
    new CatalogStore[IO] {
      def create(
          d: CatalogDetails,
          sku: String
      ): IO[Either[SkuAlreadyExists, Catalog]] =
        IO.raiseError(new NotImplementedError())
      def get(id: CatalogId): IO[Option[Catalog]] = IO.pure(None)
      def update(
          id: CatalogId,
          d: CatalogDetails,
          status: Option[CatalogStatus]
      ): IO[Option[Catalog]] =
        IO.pure(None)
      def delete(id: CatalogId): IO[Boolean] = IO.pure(false)
      def list(
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int,
          search: Option[CatalogSearch]
      ): IO[(List[Catalog], Long)] =
        IO.pure((Nil, 0L))
      def ping: IO[Boolean] = IO.pure(true)
    }

  private val notReadyStore: CatalogStore[IO] =
    new CatalogStore[IO] {
      def create(
          d: CatalogDetails,
          sku: String
      ): IO[Either[SkuAlreadyExists, Catalog]] =
        IO.raiseError(new NotImplementedError())
      def get(id: CatalogId): IO[Option[Catalog]] = IO.pure(None)
      def update(
          id: CatalogId,
          d: CatalogDetails,
          status: Option[CatalogStatus]
      ): IO[Option[Catalog]] =
        IO.pure(None)
      def delete(id: CatalogId): IO[Boolean] = IO.pure(false)
      def list(
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int,
          search: Option[CatalogSearch]
      ): IO[(List[Catalog], Long)] =
        IO.pure((Nil, 0L))
      def ping: IO[Boolean] = IO.pure(false)
    }

  test("GET /health returns 200") {
    val routes = HealthRoutes.routes[IO](readyStore)
    for {
      response <- routes.orNotFound.run(Request[IO](Method.GET, uri"/health"))
    } yield assertEquals(response.status, Status.Ok)
  }

  test("GET /health/ready returns 200 when the store is ready") {
    val routes = HealthRoutes.routes[IO](readyStore)
    for {
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/health/ready")
      )
    } yield assertEquals(response.status, Status.Ok)
  }

  test("GET /health/ready returns 503 when the store is not ready") {
    val routes = HealthRoutes.routes[IO](notReadyStore)
    for {
      response <- routes.orNotFound.run(
        Request[IO](Method.GET, uri"/health/ready")
      )
    } yield assertEquals(response.status, Status.ServiceUnavailable)
  }
}
