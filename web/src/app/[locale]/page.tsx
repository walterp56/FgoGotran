import Image from "next/image";
import { ArrowRight, BookOpen, Database, Download, Languages, WifiOff } from "lucide-react";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import { ExampleSlideshow, type ExampleImage } from "@/components/ExampleSlideshow";
import { FeatureGrid } from "@/components/FeatureGrid";
import { SectionHeader } from "@/components/SectionHeader";
import { featureDefs, modeCardDefs, siteConfig, summonExampleImage, type Feature } from "@/data/site";
import { listLocalizedImages, localizedImage } from "@/lib/localizedImage";
import { pageMetadata } from "@/lib/seo";

const storyLibraryPointDefs = [
  { id: "offline", icon: WifiOff },
  { id: "chapter", icon: Database },
  { id: "source", icon: Languages }
];

type HomePageProps = {
  params: Promise<{ locale: string }>;
};

export async function generateMetadata({ params }: HomePageProps) {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "home" });
  return pageMetadata(locale, "", { description: t("lede") });
}

export default async function HomePage({ params }: HomePageProps) {
  const { locale } = await params;
  setRequestLocale(locale);
  const t = await getTranslations("home");
  const modes = await getTranslations("modes");

  const existingExamples: ExampleImage[] = listLocalizedImages(locale, "examples").map((src, index) => ({
    src,
    alt: t("heroImageAlt", { number: index + 1 })
  }));
  const heroExamples: ExampleImage[] = [
    ...existingExamples.slice(0, 1),
    { src: localizedImage(locale, summonExampleImage), alt: t("summonImageAlt") },
    ...existingExamples.slice(1)
  ];

  const features: Feature[] = featureDefs.map((def) => ({
    ...def,
    title: t(`features.${def.id}.title`),
    body: t(`features.${def.id}.body`)
  }));

  const modeCards: Feature[] = modeCardDefs.map((def) => ({
    ...def,
    title: modes(`${def.id}.title`),
    body: modes(`${def.id}.body`)
  }));

  return (
    <>
      <section className="hero">
        <div className="hero-inner">
          <div className="hero-content">
            <p className="eyebrow">{t("eyebrow")}</p>
            <h1>{t("title")}</h1>
            <p className="hero-lede">{t("lede")}</p>
            <div className="hero-actions">
              <Link className="primary-button" href="/download">
                <Download size={19} aria-hidden="true" />
                {t("downloadApk")}
              </Link>
              <Link className="secondary-button" href="/guide">
                <BookOpen size={19} aria-hidden="true" />
                {t("guide")}
              </Link>
              <a className="icon-button" href={siteConfig.githubUrl} target="_blank" rel="noreferrer">
                <Image src="/download-icons/github.svg" alt="" width={19} height={19} aria-hidden="true" />
                GitHub
              </a>
            </div>
            <div className="hero-mini-status">
              <span>{t("miniStatus")}</span>
            </div>
          </div>

          <div className="hero-screen" aria-label="FgoGotran screenshot examples">
            <div className="example-showcase">
              <ExampleSlideshow examples={heroExamples} intervalMs={3000} />
            </div>
          </div>
        </div>
      </section>

      <section className="section section-band">
        <SectionHeader
          eyebrow={t("featuresEyebrow")}
          title={t("featuresTitle")}
          body={t("featuresBody")}
        />
        <FeatureGrid items={features} />
      </section>

      <section className="section">
        <div className="story-library-home-panel">
          <div className="story-library-home-copy">
            <p className="eyebrow">{t("storyLibraryEyebrow")}</p>
            <h2>{t("storyLibraryTitle")}</h2>
            <p>{t("storyLibraryBody")}</p>
            <Link className="primary-button" href="/story-library">
              <BookOpen size={18} aria-hidden="true" />
              {t("storyLibraryCta")}
              <ArrowRight size={16} aria-hidden="true" />
            </Link>
          </div>
          <div className="story-library-home-points">
            {storyLibraryPointDefs.map(({ id, icon: Icon }) => (
              <article className="story-library-home-point" key={id}>
                <span className="story-library-home-point-icon">
                  <Icon size={18} aria-hidden="true" />
                </span>
                <div>
                  <h3>{t(`storyLibraryPoints.${id}.title`)}</h3>
                  <p>{t(`storyLibraryPoints.${id}.body`)}</p>
                </div>
              </article>
            ))}
          </div>
        </div>
      </section>

      <section className="section section-band">
        <SectionHeader
          eyebrow={t("modesEyebrow")}
          title={t("modesTitle")}
          body={t("modesBody")}
        />
        <FeatureGrid items={modeCards} />
      </section>
    </>
  );
}
