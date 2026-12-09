// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.IO
import com.dimafeng.testcontainers.PostgreSQLContainer
import com.dimafeng.testcontainers.munit.TestContainerForAll
import munit.CatsEffectSuite
import org.testcontainers.utility.DockerImageName

import java.sql.DriverManager

class MigrationsSuite extends CatsEffectSuite with TestContainerForAll {

  override val containerDef: PostgreSQLContainer.Def =
    PostgreSQLContainer.Def(dockerImageName =
      DockerImageName.parse("postgres:16-alpine")
    )

  test("running migrations creates the catalog table") {
    withContainers { postgres =>
      val config = PostgresConfig(
        host = postgres.host,
        port = postgres.mappedPort(5432),
        database = postgres.databaseName,
        user = postgres.username,
        password = postgres.password
      )

      Migrations.run[IO](config).map { _ =>
        val conn = DriverManager.getConnection(
          postgres.jdbcUrl,
          postgres.username,
          postgres.password
        )
        try {
          val rs = conn
            .createStatement()
            .executeQuery(
              "select column_name, data_type from information_schema.columns where table_name = 'catalog' order by ordinal_position"
            )
          val columns = Iterator
            .unfold(())(_ =>
              if (rs.next()) Some((rs.getString("column_name"), ())) else None
            )
            .toList
          assertEquals(
            columns,
            List(
              "id",
              "name",
              "description",
              "price_cents",
              "sku",
              "created_at",
              "updated_at",
              "long_description",
              "image_url",
              "image_alt",
              "status"
            )
          )
        } finally conn.close()
      }
    }
  }

  test("an image url without alt text violates the pairing check") {
    withContainers { postgres =>
      val config = PostgresConfig(
        host = postgres.host,
        port = postgres.mappedPort(5432),
        database = postgres.databaseName,
        user = postgres.username,
        password = postgres.password
      )

      Migrations.run[IO](config).map { _ =>
        val conn = DriverManager.getConnection(
          postgres.jdbcUrl,
          postgres.username,
          postgres.password
        )
        try {
          val error = intercept[java.sql.SQLException] {
            conn
              .createStatement()
              .executeUpdate(
                """INSERT INTO "catalog" (id, name, description, price_cents, sku, image_url)
                  |VALUES (gen_random_uuid(), 'W', '', 1, 'sku-check-1', 'https://example.com/a.jpg')""".stripMargin
              )
          }
          assert(
            error.getMessage.contains("catalog_image_url_alt_paired"),
            error.getMessage
          )
        } finally conn.close()
      }
    }
  }

  private def withMigrated[A](postgres: PostgreSQLContainer)(
      body: java.sql.Connection => A
  ): IO[A] = {
    val config = PostgresConfig(
      host = postgres.host,
      port = postgres.mappedPort(5432),
      database = postgres.databaseName,
      user = postgres.username,
      password = postgres.password
    )
    Migrations.run[IO](config).map { _ =>
      val conn = DriverManager.getConnection(
        postgres.jdbcUrl,
        postgres.username,
        postgres.password
      )
      try body(conn)
      finally conn.close()
    }
  }

  test("status defaults to active (gluon ADM-15)") {
    withContainers { postgres =>
      withMigrated(postgres) { conn =>
        conn
          .createStatement()
          .executeUpdate(
            """INSERT INTO "catalog" (id, name, description, price_cents, sku)
              |VALUES (gen_random_uuid(), 'W', '', 1, 'sku-status-default')""".stripMargin
          )
        val rs = conn
          .createStatement()
          .executeQuery(
            """SELECT status FROM "catalog" WHERE sku = 'sku-status-default'"""
          )
        rs.next()
        assertEquals(rs.getString("status"), "active")
      }
    }
  }

  test("a status other than active or retired violates the status check") {
    withContainers { postgres =>
      withMigrated(postgres) { conn =>
        val error = intercept[java.sql.SQLException] {
          conn
            .createStatement()
            .executeUpdate(
              """INSERT INTO "catalog" (id, name, description, price_cents, sku, status)
                |VALUES (gen_random_uuid(), 'W', '', 1, 'sku-status-bad', 'deleted')""".stripMargin
            )
        }
        assert(
          error.getMessage.contains("catalog_status_check"),
          error.getMessage
        )
      }
    }
  }

  test("the filtered list is backed by a (status, created_at, id) index") {
    withContainers { postgres =>
      withMigrated(postgres) { conn =>
        val rs = conn
          .createStatement()
          .executeQuery(
            "SELECT indexdef FROM pg_indexes WHERE indexname = 'catalog_status_created_at_id_idx'"
          )
        assert(rs.next(), "index catalog_status_created_at_id_idx missing")
        assert(
          rs.getString("indexdef")
            .contains("(status, created_at DESC, id DESC)"),
          rs.getString("indexdef")
        )
      }
    }
  }
}
