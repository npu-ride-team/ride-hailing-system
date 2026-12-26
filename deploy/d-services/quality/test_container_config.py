"""Check the pinned Testcontainers/Docker SDK configuration without launching a daemon."""

from unittest import TestCase, main
from unittest.mock import patch
from docker.utils import convert_port_bindings
from resilience import Containers


class ContainerConfiguration(TestCase):
    @patch("testcontainers.core.container.DockerClient")
    def test_disposable_loopback_port_and_private_database(self, client):
        for service in ("pricing", "payment"):
            container = Containers.container(service, "fixture")
            self.assertEqual(service, container.dbname)
            self.assertEqual(service, container.username)
            self.assertNotEqual(container.password, container.root_password)
            self.assertEqual(
                {"3306/tcp": [{"HostIp": "127.0.0.1", "HostPort": ""}]},
                convert_port_bindings(container.ports),
            )

    def test_startup_failure_releases_first_database(self):
        databases = Containers()
        with patch.object(databases, "container") as create:
            first = create.return_value
            first.get_container_host_ip.return_value = "127.0.0.1"
            first.get_exposed_port.return_value = 33060
            create.side_effect = [first, RuntimeError("failed second startup")]
            try:
                with self.assertRaisesRegex(RuntimeError, "second startup"):
                    databases.start()
                self.assertIn("127.0.0.1:33060/pricing", databases.env("pricing")["DB_URL"])
            finally:
                databases.close()
            first.__exit__.assert_called_once()


if __name__ == "__main__":
    main()
