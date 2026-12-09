// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.CatalogStatusFilter

import cats.effect.IO
import catalogservice.domain.{Catalog, CatalogDetails, Image, SkuAlreadyExists}

/** Test helpers for building store inputs. */
object CatalogFixtures {

  /** The operator gate route tests run with (gluon ADM-16). */
  val operatorAuth: OperatorAuth =
    OperatorAuth(Some("test-operator-token"), "dev-operator")

  /** Sent on every request by suites not testing the gate itself. */
  val operatorHeader: org.http4s.headers.Authorization =
    org.http4s.headers.Authorization(
      org.http4s.Credentials
        .Token(org.http4s.AuthScheme.Bearer, "test-operator-token")
    )

  /** Card-only details: no long description, no image. */
  def details(
      name: String,
      description: String,
      priceCents: Int
  ): CatalogDetails = CatalogDetails(name, description, priceCents, None, None)

  /** Details with overlay copy and an image, for round-trip tests. */
  val withCopyAndImage: CatalogDetails = CatalogDetails(
    "Widget",
    "A very fine widget",
    1999,
    Some("A long paragraph about the widget."),
    Some(Image("https://images.unsplash.com/photo-1?w=800", "A widget"))
  )

  /** A SKU unique per call, for suites sharing one database across tests. */
  def uniqueSku(prefix: String): String =
    s"$prefix-${java.util.UUID.randomUUID()}"

  /** Unwraps a create the test expects to succeed; a duplicate SKU fails it. */
  extension (created: IO[Either[SkuAlreadyExists, Catalog]])
    def assumeCreated: IO[Catalog] =
      created.flatMap(
        _.fold(
          e =>
            IO.raiseError(new AssertionError(s"unexpected duplicate ${e.sku}")),
          IO.pure
        )
      )

  /** Always a miss, never caches, ignores invalidation - for tests not
    * exercising cache-aside behaviour.
    */
  val noOpListCache: CatalogListCache[IO] =
    new CatalogListCache[IO] {
      def get(
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int
      ): IO[CachedPage] =
        IO.pure(CachedPage.Miss(0L))
      def set(
          generation: Long,
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int,
          catalogs: List[CatalogSummaryResponse],
          total: Long
      ): IO[Unit] = IO.unit
      def invalidate: IO[Unit] = IO.unit
    }
}
