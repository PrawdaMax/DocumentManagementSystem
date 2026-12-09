import json
import logging
import os
import time

import pika
from elasticsearch import Elasticsearch, TransportError

INDEX_QUEUE = "index-queue"
INDEX = "documents"
# Wartezeiten zwischen den Versuchen, zusammen gut 30 s: genug für einen Neustart von Elasticsearch
RETRY_DELAYS = (2, 4, 8, 16)

log = logging.getLogger("indexing-worker")


class IndexingWorker:
    def __init__(self, elasticsearch, sleep=time.sleep):
        self.elasticsearch = elasticsearch
        self.sleep = sleep

    def index(self, document_id, document):
        """Indexiert das Dokument, bei Verbindungsfehlern und Timeouts mit Wiederholungen."""
        for delay in (*RETRY_DELAYS, None):
            try:
                # Die Dokument-ID als Elasticsearch-ID: Ein zweiter Auftrag überschreibt den alten Eintrag
                self.elasticsearch.index(index=INDEX, id=str(document_id), document=document)
                return
            except TransportError as e:
                if delay is None:
                    raise
                log.warning("Elasticsearch not reachable (%s), retrying document %s in %d s", e, document_id, delay)
                self.sleep(delay)

    def on_message(self, channel, method, properties, body):
        try:
            message = json.loads(body)
            document_id = message["documentId"]
            document = {
                "documentId": document_id,
                "title": message["title"],
                "content": message["content"],
            }
            log.info("Indexing document %s", document_id)
            self.index(document_id, document)
            channel.basic_ack(delivery_tag=method.delivery_tag)
        except Exception:
            log.exception("Discarding message %s", body)
            channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)


def main():
    logging.basicConfig(level="INFO", format="%(asctime)s %(levelname)s %(message)s")
    logging.getLogger("pika").setLevel("CRITICAL")
    logging.getLogger("elastic_transport").setLevel("WARNING")

    worker = IndexingWorker(Elasticsearch(os.environ["ELASTICSEARCH_URL"]))

    parameters = pika.URLParameters(os.environ["RABBITMQ_URL"])
    # Die Wiederholungen blockieren den Thread, der Heartbeat darf deshalb nicht zu kurz sein
    parameters.heartbeat = 600
    channel = pika.BlockingConnection(parameters).channel()
    channel.queue_declare(queue=INDEX_QUEUE, durable=True)
    channel.basic_consume(queue=INDEX_QUEUE, on_message_callback=worker.on_message)

    log.info("Waiting for index jobs on queue %s", INDEX_QUEUE)
    channel.start_consuming()


if __name__ == "__main__":
    main()
