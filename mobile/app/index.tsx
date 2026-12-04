import { Redirect } from "expo-router";
import { useApiSession } from "../src/api/session";
import { FormScreen } from "../src/components/forms";
import { T } from "../src/components/Text";
import { PrimaryButton, ScreenHeader } from "../src/components/ui";
import { t } from "../src/i18n";

export default function Index() {
  const { status, session, retryStorage } = useApiSession();
  if (status === "loading") return null;
  if (status === "storageError") {
    return (
      <FormScreen footer={<PrimaryButton label={t("account.retry")} onPress={retryStorage} />}>
        <ScreenHeader title={t("auth.storageErrorTitle")} />
        <T>{t("auth.storageReadError")}</T>
      </FormScreen>
    );
  }
  return <Redirect href={session?.kind === "oidc" ? "/home" : "/onboarding"} />;
}
