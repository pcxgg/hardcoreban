package sh.pcx.hardcoreban.common.storage;

/**
 * The database is reachable but does not (yet) hold a schema this build can read. Thrown to
 * read-only clients (the proxy), which never create or migrate tables themselves.
 */
public class SchemaNotReadyException extends StorageException {

    private static final long serialVersionUID = 1L;

    public SchemaNotReadyException(String message) {
        super(message);
    }
}
