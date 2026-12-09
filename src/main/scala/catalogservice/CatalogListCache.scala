// SPDX-License-Identifier: MIT

package catalogservice

import cats.Monad
import cats.effect.{Async, Concurrent, Ref, Resource}
import cats.syntax.all._
import catalogservice.domain.CatalogStatusFilter
import dev.profunktor.redis4cats.Redis
import dev.profunktor.redis4cats.RedisCommands
import dev.profunktor.redis4cats.effect.{Log, MkRedis}
import dev.profunktor.redis4cats.log4cats.log4CatsInstance
import io.circe.Codec
import io.circe.generic.semiauto.deriveCodec
import io.circe.parser.decode
import io.circe.syntax._
import org.typelevel.log4cats.StructuredLogger
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.metrics.Meter

import scala.concurrent.duration.FiniteDuration

final case class CatalogListCacheEntry(
    catalogs: List[CatalogSummaryResponse],
    total: Long
)

object CatalogListCacheEntry {
  implicit val codec: Codec[CatalogListCacheEntry] = deriveCodec
}

/** Outcome of a list-page lookup. A miss carries the cache generation current
  * at lookup time; the caller hands it back to `set`, so a page read before a
  * write is filed under the old generation and never served after it.
  */
enum CachedPage {
  case Hit(catalogs: List[CatalogSummaryResponse], total: Long)
  case Miss(generation: Long)
}

/** Cache-aside read-through cache for `GET /catalogs` (US-1.2), keyed by the
  * status filter (gluon ADM-15) and the exact `(limit, offset)` pagination
  * params, plus a generation number. Every catalog write calls `invalidate`,
  * which bumps the generation so all previously cached pages miss at once
  * (gluon ADM-14); old entries simply age out via the TTL.
  */
trait CatalogListCache[F[_]] {
  def get(filter: CatalogStatusFilter, limit: Int, offset: Int): F[CachedPage]
  def set(
      generation: Long,
      filter: CatalogStatusFilter,
      limit: Int,
      offset: Int,
      catalogs: List[CatalogSummaryResponse],
      total: Long
  ): F[Unit]

  /** Makes every cached page a miss; called after each successful write. */
  def invalidate: F[Unit]
}

object CatalogListCache {

  /** No TTL/expiry - only used for route-level tests that don't exercise expiry
    * behavior themselves (that's `CatalogListCacheSuite`'s job, against a real
    * Redis).
    */
  def inMemory[F[_]: Concurrent]: F[CatalogListCache[F]] =
    Ref
      .of[
        F,
        (
            Long,
            Map[(Long, CatalogStatusFilter, Int, Int), CatalogListCacheEntry]
        )
      ](
        (0L, Map.empty)
      )
      .map { ref =>
        new CatalogListCache[F] {
          def get(
              filter: CatalogStatusFilter,
              limit: Int,
              offset: Int
          ): F[CachedPage] =
            ref.get.map { case (generation, pages) =>
              pages
                .get((generation, filter, limit, offset))
                .fold(CachedPage.Miss(generation))(entry =>
                  CachedPage.Hit(entry.catalogs, entry.total)
                )
            }

          def set(
              generation: Long,
              filter: CatalogStatusFilter,
              limit: Int,
              offset: Int,
              catalogs: List[CatalogSummaryResponse],
              total: Long
          ): F[Unit] =
            ref.update { case (current, pages) =>
              (
                current,
                pages + ((generation, filter, limit, offset) ->
                  CatalogListCacheEntry(catalogs, total))
              )
            }

          def invalidate: F[Unit] =
            ref.update { case (generation, _) => (generation + 1, Map.empty) }
        }
      }

  /** `catalog.cache.requests{result=hit|miss}` per list-page lookup (gluon
    * PERF-4.8): the hit ratio is what keeps browse traffic off Postgres.
    */
  def metered[F[_]: Monad](
      cache: CatalogListCache[F],
      meter: Meter[F]
  ): F[CatalogListCache[F]] =
    meter.counter[Long]("catalog.cache.requests").create.map { requests =>
      new CatalogListCache[F] {
        def get(
            filter: CatalogStatusFilter,
            limit: Int,
            offset: Int
        ): F[CachedPage] =
          cache.get(filter, limit, offset).flatTap { page =>
            requests.inc(
              Attribute(
                "result",
                page match {
                  case CachedPage.Hit(_, _) => "hit"
                  case CachedPage.Miss(_)   => "miss"
                }
              )
            )
          }

        def set(
            generation: Long,
            filter: CatalogStatusFilter,
            limit: Int,
            offset: Int,
            catalogs: List[CatalogSummaryResponse],
            total: Long
        ): F[Unit] =
          cache.set(generation, filter, limit, offset, catalogs, total)

        def invalidate: F[Unit] = cache.invalidate
      }
    }

  /** Holds the current generation; never expires (an INCR on a missing key
    * starts at 1, and a lost key only means one extra round of misses).
    */
  private val generationKey = "catalog-list:gen"

  private def keyFor(
      generation: Long,
      filter: CatalogStatusFilter,
      limit: Int,
      offset: Int
  ): String =
    s"catalog-list:g$generation:${filter.wire}:$limit:$offset"

  def fromRedisCommands[F[_]: Monad](
      commands: RedisCommands[F, String, String],
      ttl: FiniteDuration
  ): CatalogListCache[F] =
    new CatalogListCache[F] {
      def get(
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int
      ): F[CachedPage] =
        for {
          generation <- commands
            .get(generationKey)
            .map(_.flatMap(_.toLongOption).getOrElse(0L))
          cached <- commands.get(keyFor(generation, filter, limit, offset))
        } yield cached
          .flatMap(decode[CatalogListCacheEntry](_).toOption)
          .fold(CachedPage.Miss(generation))(entry =>
            CachedPage.Hit(entry.catalogs, entry.total)
          )

      def set(
          generation: Long,
          filter: CatalogStatusFilter,
          limit: Int,
          offset: Int,
          catalogs: List[CatalogSummaryResponse],
          total: Long
      ): F[Unit] =
        commands.setEx(
          keyFor(generation, filter, limit, offset),
          CatalogListCacheEntry(catalogs, total).asJson.noSpaces,
          ttl
        )

      def invalidate: F[Unit] = commands.incr(generationKey).void
    }

  def resource[F[_]: Async](
      config: RedisConfig,
      logger: StructuredLogger[F]
  ): Resource[F, CatalogListCache[F]] = {
    given Log[F] = log4CatsInstance(using logger)
    given MkRedis[F] = MkRedis.forAsync[F]
    Redis[F]
      .utf8(config.uri)
      .map(
        fromRedisCommands(
          _,
          FiniteDuration(config.listTtlSeconds, "seconds")
        )
      )
  }
}
