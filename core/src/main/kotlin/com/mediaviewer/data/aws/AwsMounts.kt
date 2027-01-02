package com.mediaviewer.data.aws

/** A bucket of a profile's account (spec §5.2 item 10); [region] null when `list-buckets` didn't say. */
data class AwsBucket(val name: String, val region: String? = null)

/**
 * A bucket's mount folder, beside the SSH hosts' and the containers' (`s3+photos+dev`): the bucket first, as a
 * bucket name has no `+` and a profile name may.
 */
object AwsMounts {
    private const val PREFIX = "s3+"

    data class Target(val profile: String, val bucket: String)

    fun name(profile: String, bucket: String): String = "$PREFIX$bucket+$profile"

    fun parse(name: String): Target? {
        if (!name.startsWith(PREFIX)) return null
        val rest = name.removePrefix(PREFIX)
        val bucket = rest.substringBefore('+').takeIf { it.isNotEmpty() } ?: return null
        val profile = rest.substringAfter('+', "").takeIf { it.isNotEmpty() } ?: return null
        return Target(profile, bucket)
    }

    /** `s3://photos`, as the AWS CLI names a bucket. */
    fun label(bucket: String): String = "s3://$bucket"
}
