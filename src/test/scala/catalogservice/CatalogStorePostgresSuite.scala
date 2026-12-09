// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.CatalogFixtures.{assumeCreated, details, uniqueSku}
import cats.effect.IO
import cats.syntax.all._
import com.dimafeng.testcontainers.PostgreSQLContainer
import com.dimafeng.testcontainers.munit.TestContainerForAll
import catalogservice.domain.{CatalogId, CatalogStatus, CatalogStatusFilter}
import munit.CatsEffectSuite
import org.testcontainers.utility.DockerImageName
import org.typelevel.otel4s.metrics.Meter
import purerest.metrics.{LatencyBuckets, Metrics}
import skunk.Session
import skunk.implicits._

import scala.concurrent.duration._
import scala.jdk.CollectionConverters._

class CatalogStorePostgresSuite
    extends CatsEffectSuite
    with TestContainerForAll {

  override val containerDef: PostgreSQLContainer.Def =
    PostgreSQLContainer.Def(dockerImageName =
      DockerImageName.parse("postgres:16-alpine")
    )

  private def configFor(postgres: PostgreSQLContainer): PostgresConfig =
    PostgresConfig(
      host = postgres.host,
      port = postgres.mappedPort(5432),
      database = postgres.databaseName,
      user = postgres.username,
      password = postgres.password
    )

  // TestContainerForAll shares one Postgres instance (and its "catalog"
  // table) across every test in this suite, so the `list` tests -- the
  // only ones here that assert over the *whole* table rather than rows
  // looked up by their own id -- truncate first for isolation.
  private def truncateCatalogTable(config: PostgresConfig): IO[Unit] = {
    import org.typelevel.otel4s.trace.Tracer.Implicits.noop
    import org.typelevel.otel4s.metrics.Meter.Implicits.noop
    Session
      .single[IO](
        host = config.host,
        port = config.port,
        user = config.user,
        database = config.database,
        password = Some(config.password)
      )
      .use(_.execute(sql"""TRUNCATE TABLE "catalog"""".command).void)
  }

  test("create persists an entity and returns it with a generated id") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .create(
              details("Widget", "A very fine widget", 1999),
              uniqueSku("sku-widget-1")
            )
            .assumeCreated
            .map { entity =>
              assert(entity.id.toString.nonEmpty)
            }
        }
    }
  }

  test("create produces distinct ids across calls") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations
        .run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            first <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            second <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
          } yield assertNotEquals(first.id, second.id)
        }
    }
  }

  test("get returns the persisted entity") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            found <- store.get(created.id)
          } yield assertEquals(found, Some(created))
        }
    }
  }

  test("get returns None for an unknown id") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .get(CatalogId.fromUuid(java.util.UUID.randomUUID()))
            .map(assertEquals(_, None))
        }
    }
  }

  test("update returns the updated entity and returns it") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            updated <- store.update(
              created.id,
              details("Widget", "A very fine widget", 1999),
              None
            )
          } yield {
            assertEquals(updated.map(_.id), Some(created.id))
            assert(
              updated.exists(!_.updatedAt.isBefore(created.updatedAt)),
              s"expected updatedAt not to move backwards, got: $updated"
            )
          }
        }
    }
  }

  test("update returns None for an unknown id") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .update(
              CatalogId.fromUuid(java.util.UUID.randomUUID()),
              details("Widget", "A very fine widget", 1999),
              None
            )
            .map(assertEquals(_, None))
        }
    }
  }

  test(
    "delete removes the entity and returns true, and get then returns None"
  ) {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            deleted <- store.delete(created.id)
            found <- store.get(created.id)
          } yield {
            assert(deleted)
            assertEquals(found, None)
          }
        }
    }
  }

  test("delete returns false for an unknown id") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .delete(CatalogId.fromUuid(java.util.UUID.randomUUID()))
            .map(deleted => assert(!deleted))
        }
    }
  }

  test("ping returns true against a real, reachable database") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store.ping.map(assert(_))
        }
    }
  }

  test("ping returns false when the database is unreachable") {
    withContainers { postgres =>
      val unreachableConfig = configFor(postgres).copy(port = 1)
      CatalogStore
        .postgres[IO](unreachableConfig, Meter.noop[IO])
        .use { store =>
          store.ping.map(ready => assert(!ready))
        }
    }
  }

  test(
    "create and get each record a db.client.operation.duration measurement, tagged by operation"
  ) {
    withContainers { postgres =>
      val config = configFor(postgres)
      Metrics.test[IO]("catalog-store-postgres-metrics-test").use { testMeter =>
        Migrations.run[IO](config) *> CatalogStore
          .postgres[IO](config, testMeter.meter)
          .use { store =>
            for {
              created <- store
                .create(
                  details("Widget", "A very fine widget", 1999),
                  uniqueSku("sku-widget-1")
                )
                .assumeCreated
              _ <- store.get(created.id)
              metrics <- testMeter.collectMetrics
            } yield {
              val data =
                metrics.find(_.getName == "db.client.operation.duration")
              assert(
                data.isDefined,
                s"expected a db.client.operation.duration series, got: $metrics"
              )
              data.get.getHistogramData.getPoints.asScala.foreach { point =>
                assertEquals(
                  point.getBoundaries.asScala.map(_.doubleValue).toVector,
                  LatencyBuckets.seconds.boundaries
                )
              }
              val dbOperationKey =
                io.opentelemetry.api.common.AttributeKey
                  .stringKey("db.operation")
              val operations = data.get.getHistogramData.getPoints.asScala
                .flatMap(point =>
                  Option(point.getAttributes.get(dbOperationKey))
                )
                .toSet
              assert(
                operations
                  .contains("insert") && operations.contains("select"),
                s"expected db.operation attributes for both insert and select, got: $operations"
              )
            }
          }
      }
    }
  }

  test(
    "a failing query records a db.client.operation.duration measurement tagged with error.type"
  ) {
    withContainers { postgres =>
      // Port 1 is a privileged port nothing binds to in these tests; unlike
      // `mappedPort(5432) + 1`, it can't collide with another concurrently-running
      // Testcontainers Postgres instance's dynamically assigned port.
      val unreachableConfig = configFor(postgres).copy(port = 1)
      Metrics.test[IO]("catalog-store-postgres-metrics-test").use { testMeter =>
        CatalogStore
          .postgres[IO](unreachableConfig, testMeter.meter)
          .use { store =>
            for {
              result <- store
                .create(
                  details("Widget", "A very fine widget", 1999),
                  uniqueSku("sku-widget-1")
                )
                .assumeCreated
                .attempt
              metrics <- testMeter.collectMetrics
            } yield {
              assert(
                result.isLeft,
                s"expected the connection failure to propagate, got: $result"
              )
              val data =
                metrics.find(_.getName == "db.client.operation.duration")
              assert(
                data.isDefined,
                s"expected a db.client.operation.duration series, got: $metrics"
              )
              val errorTypeKey =
                io.opentelemetry.api.common.AttributeKey.stringKey(
                  "error.type"
                )
              val hasErrorAttribute =
                data.get.getHistogramData.getPoints.asScala
                  .exists(point =>
                    Option(point.getAttributes.get(errorTypeKey)).isDefined
                  )
              assert(
                hasErrorAttribute,
                s"expected a point tagged with error.type, got: ${data.get.getHistogramData.getPoints}"
              )
            }
          }
      }
    }
  }

  test(
    "full CRUD lifecycle: create -> read -> patch -> delete -> read-404, plus a readiness check"
  ) {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            ready <- store.ping
            created <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            read1 <- store.get(created.id)
            updated <- store.update(
              created.id,
              details("Widget", "A very fine widget", 1999),
              None
            )
            read2 <- store.get(created.id)
            deleted <- store.delete(created.id)
            read3 <- store.get(created.id)
          } yield {
            assert(ready, "expected the database to be ready")
            assertEquals(read1, Some(created))
            assertEquals(updated.map(_.name), Some("Widget"))
            assertEquals(updated.map(_.description), Some("A very fine widget"))
            assertEquals(updated.map(_.priceCents), Some(1999))
            assertEquals(updated.map(_.sku), Some(created.sku))
            assertEquals(read2, updated)
            assert(deleted, "expected delete to report the entity existed")
            assertEquals(read3, None)
          }
        }
    }
  }

  test("list returns an empty list and zero total for an empty table") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .list(CatalogStatusFilter.All, 20, 0)
            .map(assertEquals(_, (Nil, 0L)))
        }
    }
  }

  private def tieCreatedAt(config: PostgresConfig): IO[Unit] = {
    import org.typelevel.otel4s.trace.Tracer.Implicits.noop
    import org.typelevel.otel4s.metrics.Meter.Implicits.noop
    Session
      .single[IO](
        host = config.host,
        port = config.port,
        user = config.user,
        database = config.database,
        password = Some(config.password)
      )
      .use(
        _.execute(
          sql"""UPDATE "catalog" SET created_at = '2026-01-01T00:00:00Z'""".command
        ).void
      )
  }

  test("list returns entities newest-first") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            first <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            second <- store
              .create(
                details("Gadget", "A very fine gadget", 2999),
                uniqueSku("sku-gadget-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            third <- store
              .create(
                details("Gizmo", "A very fine gizmo", 3999),
                uniqueSku("sku-gizmo-1")
              )
              .assumeCreated
            result <- store.list(CatalogStatusFilter.All, 20, 0)
          } yield assertEquals(
            result._1.map(_.id),
            List(third.id, second.id, first.id)
          )
        }
    }
  }

  test("list respects limit and offset") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            first <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            second <- store
              .create(
                details("Gadget", "A very fine gadget", 2999),
                uniqueSku("sku-gadget-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            third <- store
              .create(
                details("Gizmo", "A very fine gizmo", 3999),
                uniqueSku("sku-gizmo-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            fourth <- store
              .create(
                details("Doohickey", "A very fine doohickey", 4999),
                uniqueSku("sku-doohickey-1")
              )
              .assumeCreated
            _ <- IO.sleep(2.millis)
            fifth <- store
              .create(
                details("Thingamajig", "A very fine thingamajig", 5999),
                uniqueSku("sku-thingamajig-1")
              )
              .assumeCreated
            result <- store.list(CatalogStatusFilter.All, 2, 1)
          } yield assertEquals(result._1.map(_.id), List(fourth.id, third.id))
        }
    }
  }

  test("list returns the correct total count regardless of page size") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            _ <- store
              .create(
                details("Widget", "A very fine widget", 1999),
                uniqueSku("sku-widget-1")
              )
              .assumeCreated
            _ <- store
              .create(
                details("Gadget", "A very fine gadget", 2999),
                uniqueSku("sku-gadget-1")
              )
              .assumeCreated
            _ <- store
              .create(
                details("Gizmo", "A very fine gizmo", 3999),
                uniqueSku("sku-gizmo-1")
              )
              .assumeCreated
            _ <- store
              .create(
                details("Doohickey", "A very fine doohickey", 4999),
                uniqueSku("sku-doohickey-1")
              )
              .assumeCreated
            _ <- store
              .create(
                details("Thingamajig", "A very fine thingamajig", 5999),
                uniqueSku("sku-thingamajig-1")
              )
              .assumeCreated
            result <- store.list(CatalogStatusFilter.All, 2, 0)
          } yield {
            assertEquals(result._1.size, 2)
            assertEquals(result._2, 5L)
          }
        }
    }
  }

  test(
    "list pages through tied created_at rows by id, newest first, with no repeats"
  ) {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- (1 to 5).toList
              .traverse(n =>
                store
                  .create(details(s"Item $n", "", n), s"sku-$n")
                  .assumeCreated
              )
            _ <- tieCreatedAt(config)
            pages <- (0 until 5).toList
              .traverse(offset =>
                store.list(CatalogStatusFilter.All, 1, offset)
              )
          } yield assertEquals(
            pages.flatMap(_._1).map(c => CatalogId.render(c.id)),
            created.map(c => CatalogId.render(c.id)).sorted.reverse
          )
        }
    }
  }

  test("create and get round-trip long description and image") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(CatalogFixtures.withCopyAndImage, uniqueSku("sku-copy-1"))
              .assumeCreated
            found <- store.get(created.id)
          } yield {
            val expected = CatalogFixtures.withCopyAndImage
            assertEquals(found, Some(created))
            assertEquals(created.longDescription, expected.longDescription)
            assertEquals(created.image, expected.image)
          }
        }
    }
  }

  test("create without copy or image round-trips None") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(
                details("Widget", "Plain", 1999),
                uniqueSku("sku-plain-1")
              )
              .assumeCreated
            found <- store.get(created.id)
          } yield assertEquals(
            found.map(c => (c.longDescription, c.image)),
            Some((None, None))
          )
        }
    }
  }

  test("update with no copy or image clears them (full replace)") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(
                CatalogFixtures.withCopyAndImage,
                uniqueSku("sku-clear-1")
              )
              .assumeCreated
            updated <- store.update(
              created.id,
              details("Widget", "Plain", 1999),
              None
            )
            found <- store.get(created.id)
          } yield {
            assertEquals(
              updated.map(c => (c.longDescription, c.image)),
              Some((None, None))
            )
            assertEquals(
              found.map(c => (c.longDescription, c.image)),
              Some((None, None))
            )
          }
        }
    }
  }

  test("list returns long description and image") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *>
        CatalogStore
          .postgres[IO](config, Meter.noop[IO])
          .use { store =>
            for {
              _ <- store
                .create(
                  CatalogFixtures.withCopyAndImage,
                  uniqueSku("sku-list-1")
                )
                .assumeCreated
              page <- store.list(CatalogStatusFilter.All, 20, 0)
            } yield assertEquals(
              page._1.map(c => (c.longDescription, c.image)),
              List(
                (
                  CatalogFixtures.withCopyAndImage.longDescription,
                  CatalogFixtures.withCopyAndImage.image
                )
              )
            )
          }
    }
  }

  test("create rejects a duplicate SKU via the unique index") {
    withContainers { postgres =>
      val config = configFor(postgres)
      val sku = uniqueSku("sku-dup")
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            _ <- store.create(details("Widget", "", 1999), sku).assumeCreated
            second <- store.create(details("Gadget", "", 2999), sku)
          } yield assertEquals(
            second,
            Left(catalogservice.domain.SkuAlreadyExists(sku))
          )
        }
    }
  }

  // gluon ADM-15: status

  test("create makes an active entry") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          store
            .create(details("Widget", "", 1999), uniqueSku("sku-st"))
            .assumeCreated
            .map(c => assertEquals(c.status, CatalogStatus.Active))
        }
    }
  }

  test("update sets a given status and keeps it when none is given") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> CatalogStore
        .postgres[IO](config, Meter.noop[IO])
        .use { store =>
          for {
            created <- store
              .create(details("Widget", "", 1999), uniqueSku("sku-st"))
              .assumeCreated
            retired <- store.update(
              created.id,
              details("Widget", "", 1999),
              Some(CatalogStatus.Retired)
            )
            edited <- store.update(
              created.id,
              details("Widget 2", "", 1999),
              None
            )
            found <- store.get(created.id)
            restored <- store.update(
              created.id,
              details("Widget 2", "", 1999),
              Some(CatalogStatus.Active)
            )
          } yield {
            assertEquals(retired.map(_.status), Some(CatalogStatus.Retired))
            assertEquals(
              edited.map(c => (c.name, c.status)),
              Some(("Widget 2", CatalogStatus.Retired))
            )
            assertEquals(found.map(_.status), Some(CatalogStatus.Retired))
            assertEquals(restored.map(_.status), Some(CatalogStatus.Active))
          }
        }
    }
  }

  test("list filters by status, newest-first, with per-filter totals") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *>
        CatalogStore
          .postgres[IO](config, Meter.noop[IO])
          .use { store =>
            for {
              _ <- store.create(details("A", "", 1), "sku-a").assumeCreated
              _ <- IO.sleep(2.millis)
              b <- store.create(details("B", "", 1), "sku-b").assumeCreated
              _ <- IO.sleep(2.millis)
              _ <- store.create(details("C", "", 1), "sku-c").assumeCreated
              _ <- store.update(
                b.id,
                details("B", "", 1),
                Some(CatalogStatus.Retired)
              )
              active <- store.list(
                CatalogStatusFilter.Only(CatalogStatus.Active),
                20,
                0
              )
              retired <- store.list(
                CatalogStatusFilter.Only(CatalogStatus.Retired),
                20,
                0
              )
              all <- store.list(CatalogStatusFilter.All, 20, 0)
              pastEnd <- store.list(
                CatalogStatusFilter.Only(CatalogStatus.Retired),
                20,
                5
              )
            } yield {
              assertEquals(
                active._1.map(_.sku) -> active._2,
                List("sku-c", "sku-a") -> 2L
              )
              assertEquals(
                retired._1.map(_.sku) -> retired._2,
                List("sku-b") -> 1L
              )
              assertEquals(
                all._1.map(_.sku) -> all._2,
                List("sku-c", "sku-b", "sku-a") -> 3L
              )
              assertEquals(pastEnd, (Nil, 1L))
            }
          }
    }
  }

  test("list searches name or SKU, case-insensitively and literally (ADM-18)") {
    withContainers { postgres =>
      val config = configFor(postgres)
      Migrations.run[IO](config) *> truncateCatalogTable(config) *>
        CatalogStore
          .postgres[IO](config, Meter.noop[IO])
          .use(CatalogSearchScenario.run)
    }
  }
}
