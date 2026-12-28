package tools.mk8.service;

import com.fasterxml.jackson.databind.JsonNode;

import tools.mk8.db.RegistryRepository;
import tools.mk8.db.Viewer;
import tools.mk8.model.Models.*;
import tools.mk8.storage.StorageService;

import java.util.Optional;

/**
 * Coordinates plugin queries, bundle validation, storage, and publishing rules.
 */
public class PluginService {

    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String message) {
            super(message);
        }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) {
            super(message);
        }
    }

    public record PublishResult(String id, String version, String sha256, String url) {}

    public record DownloadBundle(String pluginId, String version, String sha256, byte[] bytes) {}

    private final RegistryRepository repository;
    private final StorageService storage;
    private final BundleValidator validator;

    public PluginService(RegistryRepository repository, StorageService storage, BundleValidator validator) {
        this.repository = repository;
        this.storage = storage;
        this.validator = validator;
    }

    public PluginPage search(PluginFilter filter, Viewer viewer) {
        return repository.searchPlugins(filter, viewer);
    }

    public Optional<PluginDetail> getDetail(String id, String version, boolean includeReadme, Viewer viewer) {
        if (!repository.canSeePlugin(id, viewer)) return Optional.empty();
        Optional<PluginDetail> detailOpt = repository.findPluginDetail(id, version);
        if (detailOpt.isEmpty() || !includeReadme) {
            return detailOpt;
        }
        PluginDetail detail = detailOpt.get();
        String readme = storage.get(detail.version().storageKey())
                .flatMap(BundleValidator::extractReadme)
                .orElse(null);
        return Optional.of(new PluginDetail(
                detail.id(),
                detail.type(),
                detail.latestVersion(),
                detail.description(),
                detail.repositoryUrl(),
                detail.verified(),
                detail.downloads(),
                detail.author(),
                detail.version(),
                detail.versions(),
                readme
        ));
    }

    public Optional<DownloadBundle> download(String id, String version, Viewer viewer, String country, String region, String clientType) {
        if (!repository.canSeePlugin(id, viewer)) return Optional.empty();
        Optional<PluginDetail> detailOpt = repository.findPluginDetail(id, version);
        if (detailOpt.isEmpty()) {
            return Optional.empty();
        }
        PluginDetail detail = detailOpt.get();
        PluginVersionInfo ver = detail.version();
        Optional<byte[]> bytesOpt = storage.get(ver.storageKey());
        if (bytesOpt.isEmpty()) {
            return Optional.empty();
        }
        repository.recordDownload(id, ver.version(), country, region, clientType);
        return Optional.of(new DownloadBundle(id, ver.version(), ver.sha256(), bytesOpt.get()));
    }

    public DownloadStats getStats(String pluginId, Viewer viewer) {
        return repository.getStats(pluginId, viewer);
    }

    public void recordInstallerDownload(String kind, String country, String region, String clientType) {
        repository.recordInstallerDownload(kind, country, region, clientType);
    }

    public InstallerStats getInstallerStats() {
        return repository.getInstallerStats();
    }

    private static ConflictException alreadyExists(BundleValidator.ValidatedBundle bundle) {
        return new ConflictException("Version '" + bundle.version() + "' already exists for plugin '" + bundle.id() + "'.");
    }

    public PublishResult publish(long authorId, byte[] zipBytes, String repositoryUrl, String changelog) {
        return publish(authorId, zipBytes, repositoryUrl, changelog, null);
    }

    /** A version of a plugin; {@code visibility} as in {@link #listing}. */
    public PublishResult publish(long authorId, byte[] zipBytes, String repositoryUrl, String changelog, String visibility) {
        BundleValidator.ValidatedBundle bundle = validator.validate(zipBytes);

        requirePublishable(repository, "plugin", bundle.id(), bundle.version(), repository.findPluginAuthorId(bundle.id()), authorId);

        JsonNode derivedFrom = bundle.manifest().get("derivedFrom");
        if (derivedFrom != null && derivedFrom.isTextual()) {
            String s = derivedFrom.asText().trim();
            int at = s.lastIndexOf('@');
            if (repository.findPluginDetail(s.substring(0, at), s.substring(at + 1)).isEmpty()) {
                throw new BundleValidator.ValidationException("'derivedFrom': " + s + " is not published on mk8.tools.");
            }
        }

        if (repository.versionExists(bundle.id(), bundle.version())) {
            throw alreadyExists(bundle);
        }

        Listing listing = listing(repository, "plugin", bundle.id(), visibility,
                repository.findPluginAuthorId(bundle.id()).isPresent() ? repository.getPluginVisibility(bundle.id()) : null, authorId);

        String normalizedRepo = sanitizeUrl(repositoryUrl);
        // The content's hash in the key: two uploads of one version at once never overwrite each other's file.
        String storageKey = "plugins/" + bundle.id() + "/" + bundle.version() + "/" + bundle.id() + "-" + bundle.version()
                + "-" + bundle.sha256() + ".zip";

        storage.put(storageKey, zipBytes);
        try {
            repository.publishPluginVersion(
                    authorId,
                    bundle.id(),
                    bundle.type(),
                    bundle.version(),
                    bundle.description(),
                    normalizedRepo,
                    bundle.tags(),
                    bundle.capabilities(),
                    bundle.sha256(),
                    bundle.sizeBytes(),
                    storageKey,
                    bundle.manifest(),
                    bundle.files(),
                    changelog != null && !changelog.isBlank() ? changelog.trim() : null,
                    listing.visibility(),
                    listing.orgId()
            );
        } catch (IllegalStateException e) {                       // another upload of this version was recorded meanwhile
            if (repository.versionExists(bundle.id(), bundle.version())) throw alreadyExists(bundle);
            throw e;
        }

        return new PublishResult(bundle.id(), bundle.version(), bundle.sha256(), "/plugins/" + bundle.id());
    }

    /**
     * Who may publish name@version: the name's owner — or, for a name that was deleted, whoever held
     * it — and a version number never used before, even if it was deleted since (a published
     * version is a promise of exact bytes; a deleted one must not come back as other bytes).
     */
    static void requirePublishable(RegistryRepository repository, String kind, String name, String version,
                                   Optional<Long> owner, long authorId) {
        Optional<Long> holder = owner.isPresent() ? owner : repository.retiredOwner(kind, name);
        if (holder.isPresent() && holder.get() != authorId)
            throw new ForbiddenException(cap(kind) + " '" + name + "' is owned by another creator.");
        if (repository.isRetiredVersion(kind, name, version))
            throw new ConflictException("Version '" + version + "' of " + kind + " '" + name
                    + "' was published and then deleted; a version number is never reused — publish a new one.");
    }

    /** Who will see what is being published. */
    record Listing(String visibility, Long orgId) {}

    /**
     * The visibility a publisher asked for: none, PUBLIC, or PRIVATE_ORG — its author's organization or,
     * when the author is in none, nobody until the administrator releases it. ENTERPRISE reaches every
     * customer, so only the administrator gives it. Publishing never changes what is already listed.
     *
     * @param current the visibility it already has; null when this is its first version
     */
    static Listing listing(RegistryRepository repository, String kind, String name, String requested, String current, long authorId) {
        String v = requested == null ? "" : requested.trim().toUpperCase(java.util.Locale.ROOT);
        if (v.equals("ENTERPRISE"))
            throw new ForbiddenException("Only the administrator offers a " + kind + " to every customer: publish it as PRIVATE_ORG and ask for its release.");
        if (!v.isEmpty() && !v.equals("PUBLIC") && !v.equals("PRIVATE_ORG"))
            throw new BundleValidator.ValidationException("visibility must be PUBLIC or PRIVATE_ORG.");
        if (current != null) {
            if (!v.isEmpty() && v.equals("PUBLIC") != current.equals("PUBLIC"))
                throw new ConflictException(cap(kind) + " '" + name + "' is already listed as " + current + "; only the administrator changes that.");
            return new Listing(current, null);                      // a later version keeps what is there
        }
        if (!v.equals("PRIVATE_ORG")) return new Listing("PUBLIC", null);
        return new Listing(v, repository.findCreatorById(authorId)
                .flatMap(c -> repository.findActiveEnterpriseOrgForUsername(c.username()))
                .map(EnterpriseOrg::id).orElse(null));
    }

    private static String cap(String s) { return Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private static String sanitizeUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return trimmed;
        }
        return null;
    }
}
