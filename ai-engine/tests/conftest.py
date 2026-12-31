"""Sample-data tests must not depend on earlier tests populating the index."""
import pytest_asyncio

from app.rag.indexer import ensure_missing_kb_indexes


@pytest_asyncio.fixture(scope="session")
async def prepare_sample_index():
    await ensure_missing_kb_indexes()
