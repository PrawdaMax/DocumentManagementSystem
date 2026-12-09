from unittest.mock import Mock

from elasticsearch import ConnectionError as EsConnectionError

from indexing_worker.worker import INDEX, RETRY_DELAYS, IndexingWorker

BODY = b'{"documentId": 1, "title": "Invoice", "content": "Total 42 EUR"}'


def test_on_message_indexes_document_and_acks():
    elasticsearch, channel, method = Mock(), Mock(), Mock(delivery_tag=1)

    IndexingWorker(elasticsearch).on_message(channel, method, None, BODY)

    elasticsearch.index.assert_called_once_with(
        index=INDEX,
        id="1",
        document={"documentId": 1, "title": "Invoice", "content": "Total 42 EUR"},
    )
    channel.basic_ack.assert_called_once_with(delivery_tag=1)


def test_on_message_invalid_message_is_discarded():
    elasticsearch, channel, method = Mock(), Mock(), Mock(delivery_tag=1)

    IndexingWorker(elasticsearch).on_message(channel, method, None, b"not json")

    elasticsearch.index.assert_not_called()
    channel.basic_nack.assert_called_once_with(delivery_tag=1, requeue=False)
    channel.basic_ack.assert_not_called()


def test_on_message_without_content_is_discarded():
    elasticsearch, channel, method = Mock(), Mock(), Mock(delivery_tag=1)

    IndexingWorker(elasticsearch).on_message(channel, method, None, b'{"documentId": 1, "title": "Invoice"}')

    elasticsearch.index.assert_not_called()
    channel.basic_nack.assert_called_once_with(delivery_tag=1, requeue=False)


def test_on_message_elasticsearch_briefly_unreachable_retries_and_acks():
    elasticsearch, channel, method, sleep = Mock(), Mock(), Mock(delivery_tag=1), Mock()
    elasticsearch.index.side_effect = [EsConnectionError("Connection refused"), None]

    IndexingWorker(elasticsearch, sleep).on_message(channel, method, None, BODY)

    assert elasticsearch.index.call_count == 2
    sleep.assert_called_once_with(RETRY_DELAYS[0])
    channel.basic_ack.assert_called_once_with(delivery_tag=1)
    channel.basic_nack.assert_not_called()


def test_on_message_elasticsearch_unreachable_gives_up_after_all_retries(caplog):
    elasticsearch, channel, method, sleep = Mock(), Mock(), Mock(delivery_tag=1), Mock()
    elasticsearch.index.side_effect = EsConnectionError("Connection refused")

    IndexingWorker(elasticsearch, sleep).on_message(channel, method, None, BODY)

    assert elasticsearch.index.call_count == len(RETRY_DELAYS) + 1
    assert [c.args[0] for c in sleep.call_args_list] == list(RETRY_DELAYS)
    assert "Discarding message" in caplog.text
    channel.basic_nack.assert_called_once_with(delivery_tag=1, requeue=False)


def test_on_message_other_elasticsearch_error_is_discarded_without_retry():
    elasticsearch, channel, method, sleep = Mock(), Mock(), Mock(delivery_tag=1), Mock()
    elasticsearch.index.side_effect = ValueError("mapping error")

    IndexingWorker(elasticsearch, sleep).on_message(channel, method, None, BODY)

    elasticsearch.index.assert_called_once()
    sleep.assert_not_called()
    channel.basic_nack.assert_called_once_with(delivery_tag=1, requeue=False)
