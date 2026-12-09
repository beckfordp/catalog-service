// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.{Async, Clock, Concurrent, Ref, Resource, Sync}
import cats.effect.std.{Console, UUIDGen}
import cats.syntax.all._
import catalogservice.domain.{
  Catalog,
  CatalogDetails,
  CatalogSearch,
  CatalogStatus,
  CatalogStatusFilter,
  CatalogId,
  Image,
  SkuAlreadyExists
}
import fs2.io.net.Network
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.metrics.Meter
import purerest.metrics.{LatencyBuckets, PoolMetrics}
import skunk.{Session, SqlState}
import skunk.data.Arr
import skunk.codec.all._
import skunk.implicits._

import java.time.OffsetDateTime
import java.util.UUID
import scala.concurrent.duration.SECONDS

/** Persistence for catalog entries. Writes take already-parsed
  * `CatalogDetails`; `update` is a full replace of the mutable fields, except
  * `status`, which is left unchanged when not given (gluon ADM-15).
  */
trait CatalogStore[F[_]] {

  /** Left when another entry already has `sku`. */
  def create(
      details: CatalogDetails,
      sku: String
  ): F[Either[SkuAlreadyExists, Catalog]]
  def get(id: CatalogId): F[Option[Catalog]]
  def update(
      id: CatalogId,
      details: CatalogDetails,
      status: Option[CatalogStatus]
  ): F[Option[Catalog]]
  def delete(id: CatalogId): F[Boolean]

  /** A newest-first page of the entries `filter` admits (and, given a `search`,
    * whose name or SKU contains it, gluon ADM-18), and their total.
    */
  def list(
      filter: CatalogStatusFilter,
      limit: Int,
      offset: Int,
      search: Option[CatalogSearch] = None
  ): F[(List[Catalog], Long)]
  def ping: F[Boolean]
}

object CatalogStore {

  def inMemory[F[_]: Concurrent: Clock: UUIDGen]: F[CatalogStore[F]] =
    Ref.of[F, Map[CatalogId, Catalog]](Map.empty).map { ref =>
      new CatalogStore[F] {
        def create(
            details: CatalogDetails,
            sku: String
        ): F[Either[SkuAlreadyExists, Catalog]] =
          for {
            id <- UUIDGen[F].randomUUID.map(CatalogId.fromUuid)
            now <- Clock[F].realTimeInstant
            entity = Catalog(
              id,
              details.name,
              details.description,
              details.priceCents,
              sku,
              details.longDescription,
              details.image,
              CatalogStatus.Active,
              now,
              now
            )
            result <- ref.modify { entities =>
              if (entities.values.exists(_.sku == sku))
                (entities, Left(SkuAlreadyExists(sku)))
              else (entities + (id -> entity), Right(entity))
            }
          } yield result

        def get(id: CatalogId): F[Option[Catalog]] = ref.get.map(_.get(id))

        def update(
            id: CatalogId,
            details: CatalogDetails,
            status: Option[CatalogStatus]
        ): F[Option[Catalog]] =
          for {
            now <- Clock[F].realTimeInstant
            updated <- ref.modify { entities =>
              entities.get(id) match {
                case None           => (entities, None)
                case Some(existing) =>
                  val next =
                    existing.copy(
                      name = details.name,
                      description = details.description,
                      priceCents = details.priceCents,
                      longDescription = details.longDescription,
                      image = details.image,
                      status = status.getOrElse(existing.status),
                      updatedAt = now
                    )
                  (entities + (id -> next), Some(next))
              }
            }
          } yield updated

        def delete(id: CatalogId): F[Boolean] =
          ref.modify { entities =>
            if (entities.contains(id)) (entities - id, true)
            else (entities, false)
          }

        def list(
            filter: CatalogStatusFilter,
            limit: Int,
            offset: Int,
            search: Option[CatalogSearch]
        ): F[(List[Catalog], Long)] =
          ref.get.map { entities =>
            // Mirrors the SQL `ORDER BY created_at DESC, id DESC`: the id
            // tiebreak (Postgres compares uuids bytewise = lowercase-hex
            // string order) keeps pages stable when timestamps tie.
            val sorted = entities.values.toList
              .filter(c => statuses(filter).contains(c.status))
              .filter(c => search.forall(_.matches(c.name, c.sku)))
              .sortBy(c => (c.createdAt, CatalogId.render(c.id)))(using
                Ordering[(java.time.Instant, String)].reverse
              )
            (sorted.slice(offset, offset + limit), sorted.size.toLong)
          }

        def ping: F[Boolean] = Concurrent[F].pure(true)
      }
    }

  /** The statuses `filter` admits. */
  private def statuses(filter: CatalogStatusFilter): List[CatalogStatus] =
    filter match {
      case CatalogStatusFilter.Only(status) => List(status)
      case CatalogStatusFilter.All          => CatalogStatus.values.toList
    }

  private def statusArr(filter: CatalogStatusFilter): Arr[String] =
    Arr(statuses(filter).map(_.wire)*)

  /** Unique index enforcing one entry per SKU (migration V3). */
  private val skuUniqueIndex = "catalog_sku_key"

  /** Row shape shared by every query that reads a full catalog entry back. */
  private type Row = (
      UUID,
      String,
      String,
      Int,
      String,
      Option[String],
      Option[String],
      Option[String],
      CatalogStatus,
      OffsetDateTime,
      OffsetDateTime
  )

  /** `status` column; the DB check `catalog_status_check` admits only known
    * wire values, so a decode failure means schema drift.
    */
  private val catalogStatus: skunk.Codec[CatalogStatus] =
    text.eimap(v =>
      CatalogStatus.parse(v).toRight(s"unknown catalog status: $v")
    )(_.wire)

  private val row: skunk.Decoder[Row] =
    uuid *: text *: text *: int4 *: text *: text.opt *: text.opt *: text.opt *:
      catalogStatus *: timestamptz *: timestamptz

  private val columns =
    sql"""id, name, description, price_cents, sku, long_description,
          image_url, image_alt, status, created_at, updated_at"""

  /** The DB check `catalog_image_url_alt_paired` keeps url/alt paired, so a row
    * has an image exactly when both columns are set.
    */
  private def toCatalog(r: Row): Catalog = {
    val (id, name, description, priceCents, sku, long, url, alt, st, c, u) =
      r
    Catalog(
      CatalogId.fromUuid(id),
      name,
      description,
      priceCents,
      sku,
      long,
      (url, alt).mapN(Image(_, _)),
      st,
      c.toInstant,
      u.toInstant
    )
  }

  private val insertCatalog: skunk.Query[
    (
        UUID,
        String,
        String,
        Int,
        String,
        Option[String],
        Option[String],
        Option[String]
    ),
    Row
  ] =
    sql"""
      INSERT INTO "catalog" (id, name, description, price_cents, sku,
                             long_description, image_url, image_alt)
      VALUES ($uuid, $text, $text, $int4, $text, ${text.opt}, ${text.opt},
              ${text.opt})
      RETURNING $columns
    """.query(row)

  private val selectCatalog: skunk.Query[UUID, Row] =
    sql"""
      SELECT $columns
      FROM "catalog"
      WHERE id = $uuid
    """.query(row)

  private val updateCatalog: skunk.Query[
    (
        String,
        String,
        Int,
        Option[String],
        Option[String],
        Option[String],
        Option[CatalogStatus],
        UUID
    ),
    Row
  ] =
    sql"""
      UPDATE "catalog"
      SET name = $text, description = $text, price_cents = $int4,
          long_description = ${text.opt}, image_url = ${text.opt},
          image_alt = ${text.opt},
          status = COALESCE(${catalogStatus.opt}, status), updated_at = now()
      WHERE id = $uuid
      RETURNING $columns
    """.query(row)

  private val deleteCatalog: skunk.Query[UUID, UUID] =
    sql"""
      DELETE FROM "catalog"
      WHERE id = $uuid
      RETURNING id
    """.query(uuid)

  private val pingQuery: skunk.Query[skunk.Void, Int] = sql"SELECT 1".query(
    int4
  )

  // `id DESC` breaks created_at ties so offset pages never repeat or skip a
  // row. count(*) OVER() rides along with each row so the page and its total are
  // read from one consistent query result, not two separate round trips that
  // could otherwise observe different data if a write lands in between.
  // `search` is an ILIKE pattern escaped with backslash, Postgres's default
  // LIKE escape (`CatalogSearch.likePattern`), or `%` (every row) when there
  // is no search (gluon ADM-18).
  private val selectCatalogPage
      : skunk.Query[(Arr[String], String, String, Int, Int), (Row, Long)] =
    sql"""
      SELECT $columns, count(*) OVER() AS total_count
      FROM "catalog"
      WHERE status = ANY(${_text})
        AND (name ILIKE $text OR sku ILIKE $text)
      ORDER BY created_at DESC, id DESC
      LIMIT $int4 OFFSET $int4
    """.query(row ~ int8)

  // Fallback for when selectCatalogPage returns zero rows (empty table, or
  // offset past the end) -- count(*) OVER() has no row to ride along with in
  // that case, so the total still needs a direct query.
  private val countCatalog: skunk.Query[(Arr[String], String, String), Long] =
    sql"""
      SELECT count(*) FROM "catalog"
      WHERE status = ANY(${_text})
        AND (name ILIKE $text OR sku ILIKE $text)
    """.query(int8)

  def postgres[F[_]: Async: Console: Network](
      config: PostgresConfig,
      meter: Meter[F]
  ): Resource[F, CatalogStore[F]] = {
    import org.typelevel.otel4s.trace.Tracer.Implicits.noop
    import org.typelevel.otel4s.metrics.Meter.Implicits.noop
    Session
      .Builder[F]
      .withHost(config.host)
      .withPort(config.port)
      .withUserAndPassword(config.user, config.password)
      .withDatabase(config.database)
      .pooled(max = 10)
      .evalMap(PoolMetrics.instrument(meter, "catalog")(_))
      .evalMap { pool =>
        meter
          .histogram[Double]("db.client.operation.duration")
          .withUnit("s")
          .withExplicitBucketBoundaries(LatencyBuckets.seconds)
          .create
          .map { histogram =>
            /** Times a Skunk query, recording a `db.client.operation.duration`
              * measurement tagged with `db.system`/`db.operation` (OTel
              * semantic-convention names), plus `error.type` if it fails - this
              * is this service's only Postgres consumer, so it's instrumented
              * directly here rather than via a new purerest combinator.
              */
            def timed[A](operation: String)(fa: F[A]): F[A] =
              for {
                start <- Async[F].monotonic
                result <- fa.attempt
                end <- Async[F].monotonic
                outcomeAttributes = result match {
                  case Right(_)    => Nil
                  case Left(error) =>
                    List(Attribute("error.type", error.getClass.getName))
                }
                _ <- histogram.record(
                  (end - start).toUnit(SECONDS),
                  List(
                    Attribute("db.system", "postgresql"),
                    Attribute("db.operation", operation)
                  ) ++ outcomeAttributes
                )
                a <- result.liftTo[F]
              } yield a

            new CatalogStore[F] {
              def create(
                  details: CatalogDetails,
                  sku: String
              ): F[Either[SkuAlreadyExists, Catalog]] =
                for {
                  id <- Sync[F].delay(UUID.randomUUID())
                  r <- timed("insert") {
                    pool.use { session =>
                      session
                        .prepare(insertCatalog)
                        .flatMap(
                          _.unique(
                            (
                              id,
                              details.name,
                              details.description,
                              details.priceCents,
                              sku,
                              details.longDescription,
                              details.image.map(_.url),
                              details.image.map(_.alt)
                            )
                          )
                        )
                    }
                  }.map(r => toCatalog(r).asRight[SkuAlreadyExists])
                    .recover {
                      case SqlState.UniqueViolation(e)
                          if e.constraintName.contains(skuUniqueIndex) =>
                        Left(SkuAlreadyExists(sku))
                    }
                } yield r

              def get(id: CatalogId): F[Option[Catalog]] =
                timed("select") {
                  pool.use { session =>
                    session
                      .prepare(selectCatalog)
                      .flatMap(_.option(CatalogId.uuid(id)))
                  }
                }.map(_.map(toCatalog))

              def update(
                  id: CatalogId,
                  details: CatalogDetails,
                  status: Option[CatalogStatus]
              ): F[Option[Catalog]] =
                timed("update") {
                  pool.use { session =>
                    session
                      .prepare(updateCatalog)
                      .flatMap(
                        _.option(
                          (
                            details.name,
                            details.description,
                            details.priceCents,
                            details.longDescription,
                            details.image.map(_.url),
                            details.image.map(_.alt),
                            status,
                            CatalogId.uuid(id)
                          )
                        )
                      )
                  }
                }.map(_.map(toCatalog))

              def delete(id: CatalogId): F[Boolean] =
                timed("delete") {
                  pool.use { session =>
                    session
                      .prepare(deleteCatalog)
                      .flatMap(_.option(CatalogId.uuid(id)))
                      .map(_.isDefined)
                  }
                }

              def list(
                  filter: CatalogStatusFilter,
                  limit: Int,
                  offset: Int,
                  search: Option[CatalogSearch]
              ): F[(List[Catalog], Long)] = {
                val pattern =
                  search.fold(CatalogSearch.matchAll)(_.likePattern)
                for {
                  rows <- timed("list") {
                    pool.use { session =>
                      session
                        .prepare(selectCatalogPage)
                        .flatMap(
                          _.stream(
                            (
                              statusArr(filter),
                              pattern,
                              pattern,
                              limit,
                              offset
                            ),
                            1024
                          ).compile.toList
                        )
                    }
                  }
                  total <- rows.headOption match {
                    case Some((_, totalCount)) => Sync[F].pure(totalCount)
                    case None                  =>
                      timed("count") {
                        pool.use(
                          _.prepare(countCatalog)
                            .flatMap(
                              _.unique((statusArr(filter), pattern, pattern))
                            )
                        )
                      }
                  }
                } yield rows.map { case (r, _) => toCatalog(r) } -> total
              }

              def ping: F[Boolean] =
                timed("ping") {
                  pool.use(_.unique(pingQuery))
                }.attempt.map(_.isRight)
            }
          }
      }
  }
}
