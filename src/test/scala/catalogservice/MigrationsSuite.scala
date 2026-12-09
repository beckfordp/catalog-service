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
              "image_alt"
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
}
